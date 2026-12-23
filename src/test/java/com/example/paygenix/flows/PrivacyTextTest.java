package com.example.paygenix.flows;

import com.example.paygenix.support.IntegrationTest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PrivacyTextTest extends IntegrationTest {

    // T-158: read by version, because other tests publish their own texts in the shared database
    @Test
    void theSecondVersionNamesThePersonalDataTheAppStores() {
        String text = jdbc.queryForObject(
                "SELECT string_agg(content, '') FROM legal_documents WHERE type = 'PRIVACY' AND version = '2'", String.class);
        assertThat(text).contains("identity document", "phone number", "date of birth", "gender", "30 days after the review");
    }
}
