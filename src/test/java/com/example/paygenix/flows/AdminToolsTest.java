package com.example.paygenix.flows;

import com.example.paygenix.entity.EditProfile;
import com.example.paygenix.entity.User;
import com.example.paygenix.enums.Gender;
import com.example.paygenix.enums.Role;
import com.example.paygenix.repository.EditProfileRepository;
import com.example.paygenix.service.EmailService;
import com.example.paygenix.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminToolsTest extends IntegrationTest {

    @MockitoBean EmailService emailService;
    @Autowired EditProfileRepository editProfileRepository;
    @Autowired StringRedisTemplate redis;

    @Test
    void findUsersByPartOfTheirEmailOrUsername() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        User user = createUser();
        String part = user.getPublicUsername().substring(4).toUpperCase(); // case does not matter
        mockMvc.perform(get("/api/v1/admin/users").param("query", part).header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].id").value(hasItem(user.getId().intValue())))
                .andExpect(jsonPath("$.data.items[?(@.id == %d)].username".formatted(user.getId())).value(hasItem(user.getPublicUsername())));
        // a LIKE wildcard is a literal character, not "match everything"
        mockMvc.perform(get("/api/v1/admin/users").param("query", "%").header("Authorization", bearer(admin)))
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test
    void aLockedUserIsSignedOutAtOnceAndCanBeUnlocked() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        User user = createUser();
        String token = bearer(user);
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", token)).andExpect(status().isOk());

        setLocked(admin, user.getId(), "lock", "Ticket #7")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("LOCKED"));
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", token)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));

        setLocked(admin, user.getId(), "unlock", "Ticket #7")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void notYourselfNotAdminsAndOnlyForAdmins() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        setLocked(admin, admin.getId(), "lock", "Ticket #7")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CANNOT_LOCK_SELF"));
        setLocked(admin, createUser(Role.ADMIN_ROLE).getId(), "lock", "Ticket #7")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ADMIN_TARGET"));
        User user = createUser();
        mockMvc.perform(get("/api/v1/admin/users").header("Authorization", bearer(user))).andExpect(status().isForbidden());
        setLocked(user, createUser().getId(), "lock", "Ticket #7")
                .andExpect(status().isForbidden());
    }

    @Test
    void reportsAreListedByStatusAndMoveOn() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        User user = createUser();
        mockMvc.perform(post("/api/v1/reports").header("Authorization", bearer(user)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"category\":\"CARD_NOT_WORKING\",\"message\":\"Declined\",\"referenceId\":\"card 1234\"}"))
                .andExpect(status().isCreated());
        Long id = jdbc.queryForObject("SELECT id FROM problem_reports WHERE user_id = ?", Long.class, user.getId());

        mockMvc.perform(get("/api/v1/admin/reports").header("Authorization", bearer(admin)))
                .andExpect(jsonPath("$.data.items[?(@.id == %d)].username".formatted(id)).value(hasItem(user.getPublicUsername())))
                .andExpect(jsonPath("$.data.items[?(@.id == %d)].referenceId".formatted(id)).value(hasItem("card 1234")));
        mockMvc.perform(patch("/api/v1/admin/reports/{id}", id).header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("RESOLVED"));
        mockMvc.perform(get("/api/v1/admin/reports").header("Authorization", bearer(admin)))
                .andExpect(jsonPath("$.data.items[*].id").value(not(hasItem(id.intValue()))));
        mockMvc.perform(get("/api/v1/admin/reports").param("status", "RESOLVED").header("Authorization", bearer(admin)))
                .andExpect(jsonPath("$.data.items[*].id").value(hasItem(id.intValue())));
        mockMvc.perform(patch("/api/v1/admin/reports/{id}", id).header("Authorization", bearer(user))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"OPEN\"}")).andExpect(status().isForbidden());
    }

    // T-108: an admin can update a user's email only after KYC verification, with an append-only audit entry
    @Test
    void adminChangesVerifiedUserEmailRecordsAppendOnlyAuditRevokesSessionsAndNotifiesBothAddresses() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        User user = createUser();
        String oldEmail = user.getEmail();
        user.setVerificationStatus(User.VerificationStatus.VERIFIED);
        userRepository.save(user);
        editProfileRepository.save(EditProfile.builder()
                .user(user).email(oldEmail).fullName("Nigar Aliyeva")
                .phoneNumber("+994501234567").dateOfBirth(LocalDate.of(1995, 3, 2)).gender(Gender.FEMALE).build());
        String userToken = bearer(user);
        redis.opsForHash().putAll("email-change:" + user.getId(), Map.of("email", "abandoned@example.test"));

        String newEmail = "recovered-" + UUID.randomUUID() + "@example.test";
        mockMvc.perform(post("/api/v1/admin/users/{id}/email", user.getId())
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"  " + newEmail.toUpperCase() + " \",\"reason\":\"  Ticket #108, passport confirmed  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(newEmail));

        assertThat(userRepository.findById(user.getId()).orElseThrow().getEmail()).isEqualTo(newEmail);
        assertThat(editProfileRepository.findByUserId(user.getId()).orElseThrow().getEmail()).isEqualTo(newEmail);
        assertThat(redis.hasKey("email-change:" + user.getId())).isFalse();
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", userToken)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + newEmail + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());

        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT admin_id, target_user_id, action, old_value, new_value, reason FROM admin_audit_logs WHERE target_user_id = ?",
                user.getId());
        assertThat(audit)
                .containsEntry("admin_id", admin.getId())
                .containsEntry("target_user_id", user.getId())
                .containsEntry("action", "EMAIL_CHANGE")
                .containsEntry("old_value", oldEmail)
                .containsEntry("new_value", newEmail)
                .containsEntry("reason", "Ticket #108, passport confirmed");
        assertThatThrownBy(() -> jdbc.update("UPDATE admin_audit_logs SET reason = 'edited' WHERE target_user_id = ?", user.getId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM admin_audit_logs WHERE target_user_id = ?", user.getId()))
                .hasMessageContaining("append-only");

        verify(emailService, timeout(5000)).sendEmailChanged(oldEmail);
        verify(emailService, timeout(5000)).sendAdminEmailAssigned(newEmail);
    }

    @Test
    void adminEmailChangeRefusesUnverifiedSelfAdminsDuplicatesAndMailOutageDoesNotUndoCommit() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        admin.setVerificationStatus(User.VerificationStatus.VERIFIED);
        userRepository.save(admin);

        User otherAdmin = createUser(Role.ADMIN_ROLE);
        otherAdmin.setVerificationStatus(User.VerificationStatus.VERIFIED);
        userRepository.save(otherAdmin);

        User unverified = createUser();
        User verified = createUser();
        verified.setVerificationStatus(User.VerificationStatus.VERIFIED);
        userRepository.save(verified);
        User bystander = createUser();

        // unverified -> 409 KYC_REQUIRED
        changeEmail(admin, unverified.getId(), "u-" + UUID.randomUUID() + "@example.test", "Ticket #1")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KYC_REQUIRED"));
        assertThat(auditCount(unverified.getId())).isZero();

        // self -> 409 CANNOT_EDIT_SELF
        changeEmail(admin, admin.getId(), "s-" + UUID.randomUUID() + "@example.test", "Ticket #2")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CANNOT_EDIT_SELF"));

        // another admin -> 403 ADMIN_TARGET
        changeEmail(admin, otherAdmin.getId(), "a-" + UUID.randomUUID() + "@example.test", "Ticket #3")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ADMIN_TARGET"));

        // non-admin caller -> 403
        changeEmail(unverified, verified.getId(), "x-" + UUID.randomUUID() + "@example.test", "Ticket #4")
                .andExpect(status().isForbidden());

        // unknown user -> 404
        changeEmail(admin, 999_999_999L, "n-" + UUID.randomUUID() + "@example.test", "Ticket #5")
                .andExpect(status().isNotFound());

        // same email -> 400 EMAIL_UNCHANGED
        changeEmail(admin, verified.getId(), verified.getEmail().toUpperCase(), "Ticket #6")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EMAIL_UNCHANGED"));

        // taken email -> 409 EMAIL_TAKEN
        changeEmail(admin, verified.getId(), bystander.getEmail(), "Ticket #7")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));

        // invalid email or blank reason -> 400 VALIDATION_FAILED
        changeEmail(admin, verified.getId(), "not-an-email", "Ticket #8")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        changeEmail(admin, verified.getId(), "v-" + UUID.randomUUID() + "@example.test", "   ")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(auditCount(verified.getId())).isZero();

        // Google account keeps username == email in step, and a mail failure after commit does not roll back
        verified.setProvider(User.AuthProvider.GOOGLE);
        verified.setUsername(verified.getEmail());
        userRepository.save(verified);
        doThrow(new MailSendException("down")).when(emailService).sendEmailChanged(any());
        String googleNew = "g-admin-" + UUID.randomUUID() + "@example.test";
        changeEmail(admin, verified.getId(), googleNew, "Ticket #9")
                .andExpect(status().isOk());
        User reloaded = userRepository.findById(verified.getId()).orElseThrow();
        assertThat(reloaded.getEmail()).isEqualTo(googleNew);
        assertThat(reloaded.getPublicUsername()).isEqualTo(googleNew);
        verify(emailService, timeout(5000)).sendAdminEmailAssigned(googleNew);
    }

    private org.springframework.test.web.servlet.ResultActions changeEmail(User caller, Long targetId, String email, String reason)
            throws Exception {
        return mockMvc.perform(post("/api/v1/admin/users/{id}/email", targetId)
                .header("Authorization", bearer(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"reason\":\"" + reason + "\"}"));
    }

    private int auditCount(Long targetId) {
        return jdbc.queryForObject("SELECT count(*) FROM admin_audit_logs WHERE target_user_id = ?", Integer.class, targetId);
    }

    // T-159: who locked or unlocked an account, and why, stays in the append-only audit log
    @Test
    void locksAndUnlocksAreAuditedWithAReason() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        User user = createUser();

        setLocked(admin, user.getId(), "lock", "  Stolen phone, ticket #12  ").andExpect(status().isOk());
        setLocked(admin, user.getId(), "lock", "Pressed twice").andExpect(status().isOk()); // nothing changed: no entry
        setLocked(admin, user.getId(), "unlock", "Owner confirmed").andExpect(status().isOk());

        assertThat(jdbc.queryForList("SELECT admin_id, action, old_value, new_value, reason FROM admin_audit_logs "
                + "WHERE target_user_id = ? ORDER BY id", user.getId())).containsExactly(
                Map.of("admin_id", admin.getId(), "action", "LOCK", "old_value", "ACTIVE", "new_value", "LOCKED",
                        "reason", "Stolen phone, ticket #12"),
                Map.of("admin_id", admin.getId(), "action", "UNLOCK", "old_value", "LOCKED", "new_value", "ACTIVE",
                        "reason", "Owner confirmed"));
    }

    @Test
    void aLockWithoutAReasonIsRefused() throws Exception {
        User admin = createUser(Role.ADMIN_ROLE);
        User user = createUser();
        for (String reason : new String[]{"   ", "x".repeat(501)}) {
            setLocked(admin, user.getId(), "lock", reason).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        assertThat(userRepository.findById(user.getId()).orElseThrow().getStatus()).isNotEqualTo(User.Status.LOCKED);
        assertThat(auditCount(user.getId())).isZero();
    }

    private org.springframework.test.web.servlet.ResultActions setLocked(User caller, Long targetId, String action, String reason)
            throws Exception {
        return mockMvc.perform(post("/api/v1/admin/users/{id}/" + action, targetId)
                .header("Authorization", bearer(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + reason + "\"}"));
    }
}
