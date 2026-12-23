package com.example.paygenix.service;

import com.example.paygenix.dto.LegalDocumentRef;
import com.example.paygenix.entity.OnboardingFlow;
import com.example.paygenix.entity.User;
import com.example.paygenix.enums.Role;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.repository.OnboardingFlowRepository;
import com.example.paygenix.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class OnboardingService {

    private static final Duration OTP_TTL = Duration.ofSeconds(300);           // 5 dəq
    private static final Duration FLOW_TTL = Duration.ofSeconds(1800);         // 30 dəq
    private static final Duration SEND_COOLDOWN = Duration.ofSeconds(60);      // 60s
    private static final int MAX_VERIFY_ATTEMPTS = 5;

    private static final String KEY_SEND_LOCK_PREFIX = "onb:otp:send:";
    private static final String KEY_ATTEMPTS_PREFIX = "onb:otp:attempts:";

    // T-154: sign-up mails go to any address a stranger types, so they are capped per receiver and per sender.
    // shortcut: someone else can use up an address's five codes and delay its sign-up by a day (accepted, like the login lock)
    static final int MAX_MAILS_PER_EMAIL = 5;
    static final Duration MAILS_PER_EMAIL_WINDOW = Duration.ofDays(1);
    static final Duration MAILS_PER_IP_WINDOW = Duration.ofHours(1);
    private static final String KEY_MAILS_EMAIL_PREFIX = "onb:mails:email:";
    private static final String KEY_MAILS_IP_PREFIX = "onb:mails:ip:";

    // T-092: usernames are public, these caps only slow down bulk probing
    static final Duration USERNAME_CHECK_WINDOW = Duration.ofMinutes(15);
    static final int MAX_USERNAME_CHECKS_PER_FLOW = 10;

    // per client address, 30 by default; configurable so a test stack signing many users up from one address works
    @Value("${paygenix.onboarding.username-checks-per-ip:30}")
    private int maxUsernameChecksPerIp;

    @Value("${paygenix.onboarding.mails-per-ip:20}")
    private int maxMailsPerIp;

    private final OnboardingFlowRepository flowRepo;
    private final UserRepository userRepo;
    private final PasswordEncoder encoder;
    private final JwtService jwtService;
    private final EmailService emailService;
    private final RedisTemplate<String, Object> redisTemplate;
    private final StringRedisTemplate stringRedis;
    private final LegalAcceptanceService legalAcceptanceService;

    // Not @Transactional: the mail is sent here, and no database connection may wait for the mail server (T-154).
    // clientIp is the real client behind a trusted proxy (T-076)
    public String submitEmail(String email, String clientIp) {
        // the address first: once blocked, it no longer uses up any email's daily codes
        limitMails(KEY_MAILS_IP_PREFIX + LoginAttemptService.clientKey(clientIp), maxMailsPerIp, MAILS_PER_IP_WINDOW);
        enforceSendCooldown(email);
        limitMails(KEY_MAILS_EMAIL_PREFIX + normalizeEmail(email), MAX_MAILS_PER_EMAIL, MAILS_PER_EMAIL_WINDOW);

        // SEC-23: a registered email gets the same answer and also one mail, but not the code, so the flow cannot finish
        boolean registered = userRepo.existsByEmail(email);
        String otp = OtpGenerator.newOtp();

        OnboardingFlow flow = OnboardingFlow.builder()
                .id(UUID.randomUUID().toString())
                .email(email)
                .step(OnboardingFlow.Step.EMAIL_SUBMITTED)
                .otpHash(encoder.encode(otp))
                .otpExpiresAt(Instant.now().plusSeconds(OTP_TTL.toSeconds()))
                .expiresAt(Instant.now().plusSeconds(FLOW_TTL.toSeconds()))
                .build();

        flowRepo.save(flow);
        initAttempts(flow.getId());

        if (registered) {
            emailService.sendAccountExists(email);
        } else {
            emailService.sendOtp(email, otp);
        }
        return flow.getId();
    }

    @Transactional
    public String verifyOtp(String flowId, String otp) {
        OnboardingFlow flow = getFlow(flowId, OnboardingFlow.Step.EMAIL_SUBMITTED);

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

        flow.setStep(OnboardingFlow.Step.OTP_VERIFIED);
        return jwtService.generateOnboardingToken(flow);
    }

    @Transactional
    public void setFullName(String flowId, String fullName) {
        OnboardingFlow flow = getFlow(flowId, OnboardingFlow.Step.OTP_VERIFIED);
        flow.setFullName(fullName);
        flow.setStep(OnboardingFlow.Step.FULLNAME_SET);
    }

    @Transactional
    public void setUsername(String flowId, String username, String clientIp) {
        // flow first, so only a sign-up at this step can ask whether a username is taken
        OnboardingFlow flow = getFlow(flowId, OnboardingFlow.Step.FULLNAME_SET);
        // clientIp is the real client behind a trusted proxy (server.forward-headers-strategy, T-076)
        limitUsernameChecks("onb:username:ip:" + clientIp, maxUsernameChecksPerIp);
        limitUsernameChecks("onb:username:flow:" + flowId, MAX_USERNAME_CHECKS_PER_FLOW);
        if (userRepo.existsByUsername(username)) {
            throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username is already taken");
        }
        flow.setUsernameCandidate(username);
        flow.setStep(OnboardingFlow.Step.USERNAME_SET);
    }

    private void limitUsernameChecks(String key, int max) {
        limit(key, max, USERNAME_CHECK_WINDOW, "USERNAME_CHECK_LIMIT", "Too many username checks, try again later");
    }

    private void limit(String key, int max, Duration window, String code, String message) {
        Long n = stringRedis.execute(LoginAttemptService.COUNT_ATTEMPT, List.of(key),
                String.valueOf(window.toSeconds()));
        if (n == null || n > max) {
            Long ttl = stringRedis.getExpire(key);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, code, message,
                    ttl != null && ttl > 0 ? Duration.ofSeconds(ttl) : window);
        }
    }

    @Transactional
    public void setPin(String flowId, String pin, String password, List<LegalDocumentRef> acceptedLegalDocuments) {
        OnboardingFlow flow = getFlow(flowId, OnboardingFlow.Step.USERNAME_SET);
        // both were free when the flow checked them, but another sign-up may have taken them since
        if (userRepo.existsByEmail(flow.getEmail()) || userRepo.existsByUsername(flow.getUsernameCandidate())) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_TAKEN", "Email or username is already taken");
        }

        User user = User.builder()
                .email(flow.getEmail())
                .fullname(flow.getFullName())
                .username(flow.getUsernameCandidate())
                .pinHash(encoder.encode(pin))
                .passwordHash(encoder.encode(password))
                .status(User.Status.ACTIVE)
                .roles(Set.of(Role.USER_ROLE))
                .build();

        try {
            userRepo.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // a parallel sign-up took the email or username between the check and the insert
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_TAKEN", "Email or username is already taken");
        }
        // an outdated version rolls the whole sign-up back, so the user can reload the texts and retry this step
        legalAcceptanceService.accept(user.getId(), acceptedLegalDocuments);

        flow.setStep(OnboardingFlow.Step.COMPLETED);
    }

    private OnboardingFlow getFlow(String id, OnboardingFlow.Step step) {
        OnboardingFlow flow = flowRepo.findById(id).orElseThrow(ApiException::flowNotFound);

        if (flow.getStep() != step) {
            throw ApiException.invalidStep();
        }

        if (flow.getExpiresAt() != null && Instant.now().isAfter(flow.getExpiresAt())) {
            throw ApiException.flowExpired();
        }

        return flow;
    }

    // ------------------- REDIS RATE LIMIT / ATTEMPT LIMIT -------------------

    // counted the same for registered and new emails, so the limit does not tell them apart (SEC-23)
    private void limitMails(String key, int max, Duration window) {
        limit(key, max, window, "SIGN_UP_MAIL_LIMIT", "Too many codes requested, try again later");
    }

    private void enforceSendCooldown(String email) {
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
        ValueOperations<String, Object> ops = redisTemplate.opsForValue();

        Long val = ops.increment(key);
        if (val == null) {
            ops.set(key, 1, OTP_TTL);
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