package com.example.paygenix.service;

import com.example.paygenix.entity.User;
import com.example.paygenix.exceptions.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/** Counters in fixed Redis windows; going over one answers 429 with Retry-After. */
@Component
@RequiredArgsConstructor
public class RateLimiter {

    static final Duration MAIL_COOLDOWN = Duration.ofSeconds(60);
    static final int MAX_MAILS_PER_EMAIL = 5;
    private static final String MAIL_PREFIX = "code-mails:";

    private final StringRedisTemplate redis;

    @Value("${paygenix.code-mails-per-ip:20}")
    private int maxMailsPerIp;

    void count(String key, int max, Duration window, String code, String message) {
        Long n = redis.execute(LoginAttemptService.COUNT_ATTEMPT, List.of(key), String.valueOf(window.toSeconds()));
        if (n == null || n > max) {
            Long ttl = redis.getExpire(key);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, code, message,
                    ttl != null && ttl > 0 ? Duration.ofSeconds(ttl) : window);
        }
    }

    /**
     * For code mails anyone can ask for without signing in, to any address they type (T-154): 20 an hour per client
     * address across all purposes, then one a minute and 5 a day per email and purpose. Call it before looking the
     * email up, so registered and unknown emails are counted alike (SEC-23).
     * shortcut: someone else can use up an email's five codes for a day (accepted, like the login lock).
     *
     * @param clientIp the real client behind a trusted proxy (T-076)
     */
    void countCodeMail(String purpose, String email, String clientIp, String code) {
        String message = "Too many codes requested, try again later";
        // the address first: once blocked, it no longer uses up any email's daily codes
        count(MAIL_PREFIX + "ip:" + LoginAttemptService.clientKey(clientIp), maxMailsPerIp, Duration.ofHours(1), code, message);
        String normalized = User.normalizeEmail(email);
        if (!Boolean.TRUE.equals(redis.opsForValue()
                .setIfAbsent(MAIL_PREFIX + "cooldown:" + purpose + ":" + normalized, "1", MAIL_COOLDOWN))) {
            throw ApiException.otpSendTooFrequent(MAIL_COOLDOWN);
        }
        count(MAIL_PREFIX + "daily:" + purpose + ":" + normalized, MAX_MAILS_PER_EMAIL, Duration.ofDays(1), code, message);
    }
}
