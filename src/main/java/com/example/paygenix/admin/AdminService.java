package com.example.paygenix.admin;

import com.example.paygenix.cache.CacheNames;
import com.example.paygenix.entity.ProblemReport;
import com.example.paygenix.entity.User;
import com.example.paygenix.enums.ReportStatus;
import com.example.paygenix.enums.Role;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.exceptions.NotFoundException;
import com.example.paygenix.repository.EditProfileRepository;
import com.example.paygenix.repository.ProblemReportRepository;
import com.example.paygenix.repository.UserRepository;
import com.example.paygenix.service.BackgroundMail;
import com.example.paygenix.service.EmailService;
import com.example.paygenix.service.SessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Admin tools: find users and lock or unlock them; work through problem reports. Every action is logged;
 * locks, unlocks and email changes also go to the append-only audit log. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AdminService {

    private final UserRepository users;
    private final EditProfileRepository profiles;
    private final ProblemReportRepository reports;
    private final AdminAuditLogRepository auditLogs;
    private final SessionService sessionService;
    private final EmailService emailService;
    private final BackgroundMail backgroundMail;
    private final StringRedisTemplate redis;

    @Transactional(readOnly = true)
    public AdminPage<AdminUserItem> users(String query, int page, int size) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        // LIKE wildcards in the search are literal characters, not patterns
        String pattern = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        Slice<User> slice = users.search(pattern, PageRequest.of(page, size, Sort.by("id").descending()));
        return new AdminPage<>(slice.map(this::item).toList(), page, size, slice.hasNext());
    }

    /** Setting the state the account already has writes no audit entry (T-159). */
    @Transactional
    public AdminUserItem setLocked(User admin, Long userId, boolean locked, String reason) {
        User user = users.findByIdForUpdate(userId).orElseThrow(() -> new NotFoundException("User not found"));
        if (user.getId().equals(admin.getId())) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_LOCK_SELF", "You cannot lock your own account");
        }
        if (user.getRoles().contains(Role.ADMIN_ROLE)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_TARGET", "Admins are locked and unlocked in the database only");
        }
        User.Status before = user.getStatus() == null ? User.Status.ACTIVE : user.getStatus();
        User.Status after = locked ? User.Status.LOCKED : User.Status.ACTIVE;
        if (locked) {
            sessionService.revokeAll(userId); // signed out everywhere at once
        }
        if (before == after) {
            return item(user);
        }
        user.setStatus(after);
        auditLogs.save(AdminAuditLog.builder()
                .adminId(admin.getId())
                .targetUserId(userId)
                .action(locked ? "LOCK" : "UNLOCK")
                .oldValue(before.name())
                .newValue(after.name())
                .reason(reason)
                .build());
        log.info("User {} {} by admin {}", user.getId(), locked ? "locked" : "unlocked", admin.getId());
        return item(user);
    }

    /**
     * T-108: changes a user's sign-in email when they cannot access their old inbox. Requires KYC verification,
     * writes an append-only audit row, revokes all active sessions, and notifies both addresses after commit.
     */
    @Transactional
    @CacheEvict(cacheNames = CacheNames.EDIT_PROFILE_ALL, allEntries = true)
    public AdminUserItem changeEmail(User admin, Long userId, String newEmail, String reason) {
        String normalized = User.normalizeEmail(newEmail);
        String trimmedReason = reason == null ? null : reason.trim();
        if (normalized == null || normalized.isBlank()) {
            throw ApiException.validation("email: is required");
        }
        if (trimmedReason == null || trimmedReason.isBlank()) {
            throw ApiException.validation("reason: is required");
        }
        User user = users.findByIdForUpdate(userId).orElseThrow(() -> new NotFoundException("User not found"));
        if (user.getId().equals(admin.getId())) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_EDIT_SELF", "Change your own email from profile settings");
        }
        if (user.getRoles().contains(Role.ADMIN_ROLE)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_TARGET", "Admins cannot be modified here");
        }
        if (user.getVerificationStatus() != User.VerificationStatus.VERIFIED) {
            throw new ApiException(HttpStatus.CONFLICT, "KYC_REQUIRED",
                    "The user's identity must be verified before an admin can change their email");
        }
        if (normalized.equals(user.getEmail())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMAIL_UNCHANGED", "The new email must differ from the current one");
        }
        if (users.existsByEmail(normalized) || users.existsByUsername(normalized)) {
            throw emailTaken();
        }
        String oldEmail = user.getEmail();
        profiles.findByUserIdForUpdate(userId).ifPresent(profile -> profile.setEmail(normalized));
        if (user.getProvider() == User.AuthProvider.GOOGLE && user.getPublicUsername().equals(oldEmail)) {
            user.setUsername(normalized);
        }
        user.setEmail(normalized);
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw emailTaken();
        }
        auditLogs.save(AdminAuditLog.builder()
                .adminId(admin.getId())
                .targetUserId(userId)
                .action("EMAIL_CHANGE")
                .oldValue(oldEmail)
                .newValue(normalized)
                .reason(trimmedReason)
                .build());
        sessionService.revokeAll(userId);
        log.info("Email changed for verified user {} by admin {}", userId, admin.getId());

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    redis.delete("email-change:" + userId);
                } catch (RuntimeException e) {
                    log.warn("Could not clear pending email-change key for user {}: {}", userId, e.getClass().getSimpleName());
                }
            }
        });
        backgroundMail.sendAfterCommit("the admin email-change notice to user " + userId + "'s old address",
                () -> emailService.sendEmailChanged(oldEmail));
        backgroundMail.sendAfterCommit("the admin email-change notice to user " + userId + "'s new address",
                () -> emailService.sendAdminEmailAssigned(normalized));
        return item(user);
    }

    private static ApiException emailTaken() {
        return new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "Email is already taken");
    }

    @Transactional(readOnly = true)
    public AdminPage<AdminReportItem> reports(ReportStatus status, int page, int size) {
        Slice<ProblemReport> slice = reports.findByStatus(status, PageRequest.of(page, size,
                Sort.by("createdAt").descending().and(Sort.by("id").descending())));
        Map<Long, User> owners = users.findAllById(slice.map(ProblemReport::getUserId).toSet()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        return new AdminPage<>(slice.map(r -> report(r, owners.get(r.getUserId()))).toList(), page, size, slice.hasNext());
    }

    @Transactional
    public AdminReportItem setReportStatus(User admin, Long id, ReportStatus status) {
        ProblemReport r = reports.findById(id).orElseThrow(() -> new NotFoundException("Report not found"));
        r.setStatus(status);
        log.info("Report {} set to {} by admin {}", id, status, admin.getId());
        return report(r, users.findById(r.getUserId()).orElse(null));
    }

    private AdminUserItem item(User u) {
        String name = profiles.findByUserId(u.getId()).map(p -> p.getFullName()).filter(n -> n != null && !n.isBlank())
                .orElse(u.getFullname());
        return new AdminUserItem(u.getId(), u.getPublicUsername(), u.getEmail(), name,
                u.getStatus() == null ? User.Status.ACTIVE.name() : u.getStatus().name(),
                u.getVerificationStatus() == User.VerificationStatus.VERIFIED,
                u.getRoles().stream().map(Enum::name).sorted(Comparator.naturalOrder()).toList(), u.getCreatedTime());
    }

    private static AdminReportItem report(ProblemReport r, User owner) {
        return new AdminReportItem(r.getId(), r.getUserId(), owner == null ? null : owner.getPublicUsername(),
                owner == null ? null : owner.getEmail(), r.getCategory(), r.getMessage(), r.getReferenceId(), r.getStatus(),
                r.getCreatedAt());
    }
}
