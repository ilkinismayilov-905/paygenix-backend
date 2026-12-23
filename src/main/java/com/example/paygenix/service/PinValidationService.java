package com.example.paygenix.service;

import org.springframework.http.HttpStatus;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.entity.User;
import com.example.paygenix.exceptions.NotFoundException;
import com.example.paygenix.exceptions.PinRejectedException;
import com.example.paygenix.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;

/**
 * Checks the transaction PIN with an attempt limit (FLOW-7): after 5 wrong PINs, PIN checks are locked
 * for 15 minutes from the last wrong one. The user row is locked for the caller's transaction, so one
 * user's checks run one at a time; the counter lives in Redis so a wrong attempt survives the rollback
 * of the payment or transfer it belonged to.
 */
@Service
@RequiredArgsConstructor
public class PinValidationService {

    static final int MAX_ATTEMPTS = 5;
    static final Duration LOCK = Duration.ofMinutes(15);
    static final Duration RECOVERY_HOLD = Duration.ofHours(24);
    private static final String HOLD_PREFIX = "pin:recovery-hold:";
    private static final String KEY_PREFIX = "pin:failures:";
    // one step, so a lost EXPIRE cannot leave a counter at the limit with no TTL (PIN locked forever);
    // EXPIRE on every failure keeps the window sliding: 5 failures with less than 15 minutes between them
    private static final RedisScript<Long> COUNT_FAILURE = RedisScript.of("""
            local n = redis.call('INCR', KEYS[1])
            redis.call('EXPIRE', KEYS[1], ARGV[1])
            return n
            """, Long.class);

    private final UserRepository userRepository;
    private final PasswordEncoder pinEncoder;
    private final StringRedisTemplate redis;

    @Transactional(propagation = Propagation.MANDATORY)
    public void validatePin(Long userId, String rawPin) {
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new NotFoundException("User not found"));
        if (user.getPinHash() == null) {
            throw PinRejectedException.notSet();
        }
        String key = KEY_PREFIX + userId;
        String failures = redis.opsForValue().get(key);
        if (failures != null && Long.parseLong(failures) >= MAX_ATTEMPTS) {
            // later hits are not counted, so the key's TTL is the real time left on the lock
            Long ttl = redis.getExpire(key);
            if (ttl != null && ttl == -1) {
                redis.expire(key, LOCK); // an old counter without TTL would lock the PIN forever
            }
            // -1 healed to LOCK; 0 (under 0.5 s left) and -2 (expired since the read) → retry in 1 s
            throw PinRejectedException.locked(ttl == null || ttl == -1 ? LOCK : Duration.ofSeconds(Math.max(ttl, 1)));
        }

        if (!pinEncoder.matches(rawPin, user.getPinHash())) {
            Long now = redis.execute(COUNT_FAILURE, List.of(key), String.valueOf(LOCK.toSeconds()));
            throw now != null && now >= MAX_ATTEMPTS ? PinRejectedException.locked(LOCK) : PinRejectedException.invalid();
        }
        if (failures != null) {
            redis.delete(key);
        }
    }

    /** Clears the wrong-PIN counter after identity is re-established in the forgot-PIN flow (T-139). */
    public void clearLock(Long userId) {
        redis.delete(KEY_PREFIX + userId);
    }

    /**
     * Closes forgot-PIN recovery for a day after a password reset (T-155). Recovery asks for an emailed code and the
     * password; right after a reset the mailbox alone would give both. The owner is mailed about the reset meanwhile.
     */
    void holdRecovery(Long userId) {
        redis.opsForValue().set(HOLD_PREFIX + userId, "1", RECOVERY_HOLD);
    }

    void requireRecoveryAllowed(Long userId) {
        Long ttl = redis.getExpire(HOLD_PREFIX + userId); // -2: no hold
        if (ttl == null || ttl > 0) {
            throw new ApiException(HttpStatus.FORBIDDEN, "PIN_RECOVERY_ON_HOLD",
                    "The PIN cannot be recovered for a day after a password reset",
                    ttl == null ? RECOVERY_HOLD : Duration.ofSeconds(ttl));
        }
    }
}
