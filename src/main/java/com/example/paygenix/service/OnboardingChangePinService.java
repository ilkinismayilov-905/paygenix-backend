package com.example.paygenix.service;

import com.example.paygenix.dto.request.ChangePinReauthRequest;
import com.example.paygenix.dto.response.ChangePinStartResponse;
import com.example.paygenix.entity.OnboardingChangePin;
import com.example.paygenix.entity.User;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.exceptions.NotFoundException;
import com.example.paygenix.exceptions.PinAlreadySetException;
import com.example.paygenix.exceptions.PinRejectedException;
import com.example.paygenix.repository.OnboardingChangePinRepository;
import com.example.paygenix.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class OnboardingChangePinService {

    private static final Duration OTP_TTL = Duration.ofSeconds(300);
    public static final Duration FLOW_TTL = Duration.ofMinutes(15);
    private static final Duration SEND_COOLDOWN = Duration.ofSeconds(60);
    private static final int MAX_VERIFY_ATTEMPTS = 5;

    private static final String KEY_SEND_LOCK_PREFIX = "otp:send:";
    private static final String KEY_ATTEMPTS_PREFIX = "otp:attempts:";

    private final UserRepository userRepo;
    private final PasswordEncoder encoder;
    private final EmailService emailService;
    private final BackgroundMail backgroundMail;
    private final OnboardingChangePinRepository changePinRepository;
    private final RedisTemplate<String, Object> redisTemplate;
    private final PinValidationService pinValidationService;
    private final LoginAttemptService loginAttemptService;
    private final OAuthCodeService oAuthCodeService;
    private final SessionService sessionService;

    @Value("${app.frontend-url}")
    private String frontendUrl;

    // Google accounts start without a PIN (decision #12); the first one is set here, by a signed-in session alone, so
    // the owner is told (T-161).
    @Transactional
    public void setFirstPin(Long userId, String pin) {
        User user = userRepo.findByIdForUpdate(userId)
                .orElseThrow(() -> new NotFoundException("User not found"));
        if (user.getPinHash() != null) {
            throw new PinAlreadySetException();
        }
        user.setPinHash(encoder.encode(pin));
        log.info("First PIN set for user {}", userId);
        String email = user.getEmail();
        backgroundMail.sendAfterCommit("the first-PIN notice for user " + userId,
                () -> emailService.sendFirstPinSet(email, signOutAllUrl(userId)));
    }

    // T-139: normal PIN change proves knowledge of the current PIN (sharing the payment attempt lockout).
    @Transactional
    public void changeWithCurrentPin(Long userId, String currentPin, String newPin, String reEnterNewPin) {
        pinValidationService.validatePin(userId, currentPin);
        validateNewPinPair(newPin, reEnterNewPin);
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new NotFoundException("User not found"));
        if (encoder.matches(newPin, user.getPinHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PIN_UNCHANGED", "The new PIN must differ from the current one");
        }
        user.setPinHash(encoder.encode(newPin));
        userRepo.save(user);
        log.info("PIN changed with current PIN for user {}", userId);
        notifyPinChangedAfterCommit(user.getId(), user.getEmail());
    }

    // Not @Transactional: the mail is sent here, and no database connection may wait for the mail server (T-154).
    public ChangePinStartResponse startRecovery(Long userId) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new NotFoundException("User not found"));
        if (user.getPinHash() == null) {
            throw PinRejectedException.notSet();
        }

        pinValidationService.requireRecoveryAllowed(userId);

        enforceSendCoolDown(user.getEmail());

        String otp = OtpGenerator.newOtp();
        OnboardingChangePin flow = OnboardingChangePin.builder()
                .id(UUID.randomUUID().toString())
                .email(user.getEmail())
                .step(OnboardingChangePin.Step.OTP_SENT)
                .otpHash(encoder.encode(otp))
                .otpExpiresAt(Instant.now().plus(OTP_TTL))
                .build();

        changePinRepository.save(flow);
        initAttempts(flow.getId());

        emailService.sendOtp(user.getEmail(), otp);
        log.info("PIN recovery code sent for user {}", userId);
        ChangePinStartResponse.Reauth reauth = user.getProvider() == User.AuthProvider.GOOGLE
                ? ChangePinStartResponse.Reauth.GOOGLE
                : ChangePinStartResponse.Reauth.PASSWORD;
        return new ChangePinStartResponse(flow.getId(), reauth);
    }

    @Transactional
    public void verifyOtp(String flowId, String callerEmail, String otp) {
        OnboardingChangePin flow = getFlow(flowId, callerEmail, OnboardingChangePin.Step.OTP_SENT);

        if (Instant.now().isAfter(flow.getOtpExpiresAt())) {
            clearAttempts(flowId);
            throw ApiException.otpExpired();
        }

        int attempts = incrementAttemptsOrThrow(flowId);

        if (!encoder.matches(otp, flow.getOtpHash())) {
            if (attempts >= MAX_VERIFY_ATTEMPTS) {
                // T-138: keep the counter (it lives as long as the code), so later tries stay refused
                throw ApiException.tooManyAttempts();
            }
            throw ApiException.invalidOtp();
        }

        clearAttempts(flowId);

        flow.setOtpHash(null);
        flow.setOtpExpiresAt(null);
        flow.setStep(OnboardingChangePin.Step.OTP_VERIFIED);
        log.info("OTP VERIFIED");
    }

    @Transactional(readOnly = true)
    public void requireGoogleReauthReady(String flowId, Long userId) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new NotFoundException("User not found"));
        getFlow(flowId, user.getEmail(), OnboardingChangePin.Step.OTP_VERIFIED);
        if (user.getProvider() != User.AuthProvider.GOOGLE) {
            throw ApiException.invalidStep();
        }
    }

    // T-139: after the email code, forgot-PIN requires the account password (counted under LoginAttemptService)
    // or a fresh Google OIDC re-authentication bound to this user and flow.
    @Transactional
    public void reauthenticate(String flowId, Long userId, ChangePinReauthRequest request, String clientIp) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new NotFoundException("User not found"));
        pinValidationService.requireRecoveryAllowed(userId); // a flow may have started before the password reset
        OnboardingChangePin flow = getFlow(flowId, user.getEmail(), OnboardingChangePin.Step.OTP_VERIFIED);

        if (user.getProvider() == User.AuthProvider.GOOGLE) {
            if (request.oauthCode() == null || request.oauthCode().isBlank()) {
                throw ApiException.validation("Google verification code is required");
            }
            if (!oAuthCodeService.redeemPinReauth(request.oauthCode(), user.getId(), flow.getId())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "INVALID_REAUTH",
                        "Google verification expired or did not match this account");
            }
        } else {
            String password = request.password();
            if (password == null || password.isBlank()
                    || password.getBytes(StandardCharsets.UTF_8).length > 72) {
                throw ApiException.validation("Password must be 1 to 72 bytes");
            }
            loginAttemptService.countAttempt(user.getEmail(), clientIp);
            if (user.getPasswordHash() == null || !encoder.matches(password, user.getPasswordHash())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "INVALID_PASSWORD", "Password is incorrect");
            }
            loginAttemptService.succeeded(user.getEmail(), clientIp);
        }

        flow.setStep(OnboardingChangePin.Step.REAUTHENTICATED);
        log.info("PIN recovery re-authenticated for user {}", userId);
    }

    @Transactional
    public void changePin(String flowId, String callerEmail, String newPin, String reEnterNewPin) {
        OnboardingChangePin flow = getFlow(flowId, callerEmail, OnboardingChangePin.Step.REAUTHENTICATED);

        User found = userRepo.findByEmail(flow.getEmail())
                .orElseThrow(() -> new NotFoundException("User not found"));
        User user = userRepo.findByIdForUpdate(found.getId())
                .orElseThrow(() -> new NotFoundException("User not found"));

        validateNewPinPair(newPin, reEnterNewPin);

        if (user.getPinHash() != null && encoder.matches(newPin, user.getPinHash())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PIN_UNCHANGED", "The new PIN must differ from the current one");
        }

        user.setPinHash(encoder.encode(newPin));
        userRepo.save(user);
        pinValidationService.clearLock(user.getId());

        flow.setStep(OnboardingChangePin.Step.COMPLETED);
        log.info("PIN recovered for user {}", user.getId());
        notifyPinChangedAfterCommit(user.getId(), user.getEmail());
    }

    private static void validateNewPinPair(String newPin, String reEnterNewPin) {
        if (newPin == null || reEnterNewPin == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Both PIN fields are required");
        }
        // mismatch first, so a wrong pair never reveals whether one of them is the current PIN (T-140)
        if (!newPin.equals(reEnterNewPin)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PIN_MISMATCH", "The two PINs do not match");
        }
    }

    private void notifyPinChangedAfterCommit(Long userId, String email) {
        backgroundMail.sendAfterCommit("the PIN-changed alert for user " + userId,
                () -> emailService.sendPinChanged(email, signOutAllUrl(userId)));
    }

    private String signOutAllUrl(Long userId) {
        return UriComponentsBuilder.fromUriString(frontendUrl)
                .path("/security/sign-out")
                .queryParam("token", sessionService.issueSignOutAllToken(userId))
                .build().toUriString();
    }

    // SEC-20: only the user who started the flow may continue it, and only for FLOW_TTL
    private OnboardingChangePin getFlow(String id, String callerEmail, OnboardingChangePin.Step step) {
        OnboardingChangePin flow = changePinRepository.findById(id)
                .filter(f -> f.getEmail().equalsIgnoreCase(callerEmail))
                .orElseThrow(() -> new NotFoundException("PIN change flow not found"));

        if (flow.getStep() != step)
            throw ApiException.invalidStep();

        if (flow.getCreatedAt().plus(FLOW_TTL).isBefore(Instant.now()))
            throw ApiException.flowExpired();

        return flow;
    }

    private void enforceSendCoolDown(String email) {
        String key = KEY_SEND_LOCK_PREFIX + normalizeEmail(email);
        ValueOperations<String, Object> ops = redisTemplate.opsForValue();

        Boolean ok = ops.setIfAbsent(key, "1", SEND_COOLDOWN);
        if (ok == null || !ok) {
            throw ApiException.otpSendTooFrequent(SEND_COOLDOWN);
        }
    }

    private void initAttempts(String flowId) {
        String key = KEY_ATTEMPTS_PREFIX + flowId;
        redisTemplate.opsForValue().set(key, 0, OTP_TTL);
    }

    private int incrementAttemptsOrThrow(String flowId) {
        String key = KEY_ATTEMPTS_PREFIX + flowId;

        Long val = redisTemplate.opsForValue().increment(key);

        if (val == null) {
            redisTemplate.opsForValue().set(key, 1, OTP_TTL);
            return 1;
        }

        Long ttl = redisTemplate.getExpire(key);
        if (ttl == null || ttl <= 0) {
            redisTemplate.expire(key, OTP_TTL);
        }

        if (val > MAX_VERIFY_ATTEMPTS) {
            throw ApiException.tooManyAttempts();
        }

        return val.intValue();
    }

    private void clearAttempts(String flowId) {
        redisTemplate.delete(KEY_ATTEMPTS_PREFIX + flowId);
    }

    private String normalizeEmail(String email) {
        return email == null ? "" : User.normalizeEmail(email);
    }
}
