package com.example.paygenix.security;

import com.example.paygenix.dto.LegalDocumentRef;
import com.example.paygenix.entity.User;
import com.example.paygenix.exceptions.ApiException;
import com.example.paygenix.service.LegalAcceptanceService;
import com.example.paygenix.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// T-121: money moves need the active Terms and Privacy versions accepted; a new version asks again.
class LegalAcceptanceTest extends IntegrationTest {

    @Autowired LegalAcceptanceService legalAcceptanceService;

    @Test
    void transfersWaitForAcceptance() throws Exception {
        User user = createUserWithoutLegalAcceptance();
        String from = issueCard(user, "AZN");
        String to = issueCard(createUser(), "AZN");
        setBalance(from, "100.00");

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", bearer(user)))
                .andExpect(jsonPath("$.data.pendingLegalDocuments", hasSize(2)))
                .andExpect(jsonPath("$.data.pendingLegalDocuments[0].type").value("PRIVACY"))
                .andExpect(jsonPath("$.data.pendingLegalDocuments[1].type").value("TERMS"));
        transfer(user, from, to).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("LEGAL_ACCEPTANCE_REQUIRED"));
        mockMvc.perform(post("/api/v1/payment/initiate").header("Authorization", bearer(user))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"+994501234567\",\"fromCardId\":" + cardOf(from).getId() + ",\"amount\":10.00}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("LEGAL_ACCEPTANCE_REQUIRED"));

        accept(user, activeLegalDocumentsJson()).andExpect(status().isOk());
        accept(user, activeLegalDocumentsJson()).andExpect(status().isOk()); // repeat is harmless

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", bearer(user)))
                .andExpect(jsonPath("$.data.pendingLegalDocuments", hasSize(0)));
        transfer(user, from, to).andExpect(status().isOk());
    }

    @Test
    void outdatedOrPartialAcceptanceRecordsNothing() throws Exception {
        User user = createUserWithoutLegalAcceptance();

        accept(user, "[{\"type\":\"TERMS\",\"version\":\"old\"}]").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LEGAL_VERSION_OUTDATED"));
        String termsOnly = "[{\"type\":\"TERMS\",\"version\":\"" + activeVersion("TERMS") + "\"}]";
        accept(user, termsOnly).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LEGAL_VERSION_OUTDATED"));
        accept(user, "[]").andExpect(status().isBadRequest());

        assertThat(acceptanceCount(user)).isZero();
    }

    // T-125: unknown document type is client input failure (400 VALIDATION_FAILED), not 409 LEGAL_VERSION_OUTDATED
    @Test
    void unknownDocumentTypeAnswersBadRequestAndRecordsNothing() throws Exception {
        User user = createUserWithoutLegalAcceptance();

        accept(user, "[{\"type\":\"COOKIES\",\"version\":\"1\"}]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        accept(user, "[{\"type\":\"terms\",\"version\":\"" + activeVersion("TERMS") + "\"}]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        String mixedWithValid = "[{\"type\":\"TERMS\",\"version\":\"" + activeVersion("TERMS") + "\"},"
                + "{\"type\":\"COOKIES\",\"version\":\"1\"}]";
        accept(user, mixedWithValid).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        accept(user, "[null]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // direct service guard (programmatic callers without @Valid)
        assertBadServiceCall(() -> legalAcceptanceService.accept(user.getId(), null));
        assertBadServiceCall(() -> legalAcceptanceService.accept(user.getId(), Arrays.asList((LegalDocumentRef) null)));
        assertBadServiceCall(() -> legalAcceptanceService.accept(user.getId(), List.of(new LegalDocumentRef(null, "1"))));
        assertBadServiceCall(() -> legalAcceptanceService.accept(user.getId(),
                List.of(new LegalDocumentRef("TERMS", activeVersion("TERMS")), new LegalDocumentRef("COOKIES", "1"))));

        assertThat(acceptanceCount(user)).isZero();
    }

    private static void assertBadServiceCall(Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getErrorCode()).isEqualTo("VALIDATION_FAILED");
                });
    }

    @Test
    void aNewVersionMustBeAcceptedAgain() throws Exception {
        User user = createUser();
        String from = issueCard(user, "AZN");
        String to = issueCard(createUser(), "AZN");
        setBalance(from, "100.00");

        String version = "test-" + UUID.randomUUID();
        Long previous = jdbc.queryForObject("SELECT max(id) FROM legal_documents WHERE type = 'TERMS' AND is_active", Long.class);
        jdbc.update("UPDATE legal_documents SET is_active = false WHERE type = 'TERMS'");
        jdbc.update("INSERT INTO legal_documents (type, version, effective_date, content, is_active) "
                + "VALUES ('TERMS', ?, CURRENT_DATE, 'New terms', true)", version);
        try {
            publishedVersionIsAskedAgain(user, from, to, version);
        } finally {
            // later test classes expect the seeded documents
            jdbc.update("UPDATE legal_documents SET is_active = false WHERE type = 'TERMS'");
            jdbc.update("UPDATE legal_documents SET is_active = true WHERE id = ?", previous);
        }
    }

    private void publishedVersionIsAskedAgain(User user, String from, String to, String version) throws Exception {

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", bearer(user)))
                .andExpect(jsonPath("$.data.pendingLegalDocuments", hasSize(1)))
                .andExpect(jsonPath("$.data.pendingLegalDocuments[0].version").value(version));
        transfer(user, from, to).andExpect(status().isForbidden());

        // only the changed document is shown again
        accept(user, "[{\"type\":\"TERMS\",\"version\":\"" + version + "\"}]").andExpect(status().isOk());
        transfer(user, from, to).andExpect(status().isOk());
    }

    @Test
    void acceptancesCannotBeEditedOrDeleted() {
        User user = createUser();
        assertThatThrownBy(() -> jdbc.update("UPDATE user_legal_acceptances SET accepted_at = now() WHERE user_id = ?", user.getId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM user_legal_acceptances WHERE user_id = ?", user.getId()))
                .hasMessageContaining("append-only");
    }

    @Test
    void acceptingNeedsASignedInUser() throws Exception {
        mockMvc.perform(post("/api/v1/legal/acceptances").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documents\":" + activeLegalDocumentsJson() + "}"))
                .andExpect(status().isUnauthorized());
    }

    private ResultActions accept(User user, String documentsJson) throws Exception {
        return mockMvc.perform(post("/api/v1/legal/acceptances").header("Authorization", bearer(user))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"documents\":" + documentsJson + "}"));
    }

    private ResultActions transfer(User user, String from, String to) throws Exception {
        return mockMvc.perform(post("/api/v1/transfer").header("Authorization", bearer(user))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromCardId\":" + cardOf(from).getId() + ",\"toCardNumber\":\"" + to + "\",\"amount\":1.00,\"pin\":\"" + PIN + "\"}"));
    }

    private String activeVersion(String type) {
        return jdbc.queryForObject("SELECT version FROM legal_documents WHERE type = ? AND is_active", String.class, type);
    }

    private int acceptanceCount(User user) {
        return jdbc.queryForObject("SELECT count(*) FROM user_legal_acceptances WHERE user_id = ?", Integer.class, user.getId());
    }
}
