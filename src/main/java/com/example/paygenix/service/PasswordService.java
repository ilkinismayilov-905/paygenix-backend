package com.example.paygenix.service;

import com.example.paygenix.entity.User;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.exceptions.NotFoundException;
import com.example.paygenix.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Login password: reset with an emailed code, or change with the current one (T-155).
 * A reset gives the same answers whether or not the email has an account (SEC-23). It lives in Redis for 10 minutes
 * with at most 5 tries, and only the newest one per email counts. It signs out every device and, because the mailbox
 * was the only proof, closes forgot-PIN recovery for a day (PinValidationService.holdRecovery).
 * Google accounts have no password: they get a mail saying so instead of a code.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PasswordService {

    static final Duration TTL = Duration.ofMinutes(10);
    static final int MAX_ATTEMPTS = 5;
    private static final String FLOW_PREFIX = "password-reset:flow:";
    private static final String NEWEST_PREFIX = "password-reset:newest:";

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final StringRedisTemplate redis;
    private final RateLimiter rateLimiter;
    private final LoginAttemptService loginAttemptService;
    private final PinValidationService pinValidationService;
    private final SessionService sessionService;
    private final EmailService emailService;
    private final BackgroundMail backgroundMail;
    private final TransactionTemplate transactionTemplate;

    public String startReset(String email, String clientIp) {
        rateLimiter.countCodeMail("password-reset", email, clientIp, "PASSWORD_RESET_LIMIT");

        // the same work for every email, so the time taken does not tell them apart either
        Optional<User> user = users.findByEmail(email);
        boolean hasPassword = user.isPresent() && !isGoogle(user.get());
        String otp = OtpGenerator.newOtp();
        String flowId = UUID.randomUUID().toString();
        redis.opsForHash().putAll(FLOW_PREFIX + flowId, Map.of("email", email, "otpHash", encoder.encode(otp),
                "userId", hasPassword ? user.get().getId().toString() : "", "attempts", "0"));
        redis.expire(FLOW_PREFIX + flowId, TTL);
        redis.opsForValue().set(NEWEST_PREFIX + email, flowId, TTL);

        user.ifPresent(u -> backgroundMail.send("the password reset mail for user " + u.getId(), () -> {
            if (hasPassword) {
                emailService.sendPasswordResetCode(email, otp);
            } else {
                emailService.sendPasswordResetUseGoogle(email);
            }
        }));
        return flowId;
    }

    public void reset(String flowId, String otp, String newPassword) {
        String key = FLOW_PREFIX + flowId;
        // counted before the check, so parallel guesses cannot exceed the limit
        long attempts = redis.opsForHash().increment(key, "attempts", 1);
        List<Object> flow = redis.opsForHash().multiGet(key, List.of("email", "otpHash", "userId"));
        String email = (String) flow.get(0);
        if (email == null || !flowId.equals(redis.opsForValue().get(NEWEST_PREFIX + email))) {
            redis.delete(key); // the increment recreated an expired key without a TTL
            throw ApiException.otpExpired();
        }
        if (attempts > MAX_ATTEMPTS) { // the counter lives as long as the code, so later tries stay refused (T-138)
            throw ApiException.tooManyAttempts();
        }
        String userId = (String) flow.get(2);
        if (!encoder.matches(otp, (String) flow.get(1)) || userId.isEmpty()) {
            throw ApiException.invalidOtp();
        }
        if (!Boolean.TRUE.equals(redis.delete(key))) { // a parallel request used the code first
            throw ApiException.otpExpired();
        }
        String passwordHash = encoder.encode(newPassword);
        transactionTemplate.executeWithoutResult(tx -> {
            User user = users.findByIdForUpdate(Long.valueOf(userId))
                    .filter(u -> u.getEmail().equals(email) && !isGoogle(u)) // the account may have moved to another email
                    .orElseThrow(ApiException::invalidOtp);
            user.setPasswordHash(passwordHash);
            sessionService.revokeAll(user.getId());
            pinValidationService.holdRecovery(user.getId());
            notifyChanged(user);
        });
        loginAttemptService.clearLock(email);
        log.info("Password reset for user {}", userId);
    }

    /** Signs out every device except the one in use. Wrong passwords count towards the login limit. */
    @Transactional
    public void change(Long userId, UUID currentSessionId, String currentPassword, String newPassword, String clientIp) {
        // locked, so a change that checked the old password cannot overwrite a reset that finished meanwhile
        User user = users.findByIdForUpdate(userId).orElseThrow(() -> new NotFoundException("User not found"));
        if (isGoogle(user) || user.getPasswordHash() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "PASSWORD_NOT_SET", "This account has no password");
        }
        loginAttemptService.countAttempt(user.getEmail(), clientIp);
        if (!encoder.matches(currentPassword, user.getPasswordHash())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "INVALID_PASSWORD", "Password is incorrect");
        }
        loginAttemptService.succeeded(user.getEmail(), clientIp);
        if (currentPassword.equals(newPassword)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PASSWORD_UNCHANGED",
                    "The new password must differ from the current one");
        }
        user.setPasswordHash(encoder.encode(newPassword));
        sessionService.revokeOthers(userId, currentSessionId);
        notifyChanged(user);
        log.info("Password changed for user {}", userId);
    }

    private void notifyChanged(User user) {
        String email = user.getEmail();
        backgroundMail.sendAfterCommit("the password-changed notice for user " + user.getId(),
                () -> emailService.sendPasswordChanged(email));
    }

    private static boolean isGoogle(User user) {
        return user.getProvider() == User.AuthProvider.GOOGLE;
    }
}
