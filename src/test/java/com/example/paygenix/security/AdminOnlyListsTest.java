package com.example.paygenix.security;

import com.example.paygenix.entity.User;
import com.example.paygenix.enums.Role;
import com.example.paygenix.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

// SEC-11: endpoints that list every user's data are admin-only.
class AdminOnlyListsTest extends IntegrationTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/user",
            "/api/v1/profile",
            "/api/v1/transaction",
            "/api/v1/transaction/1",
            "/api/v1/transaction/between?start=01-01-2020&end=01-01-2030",
            "/api/v1/transfer",
            "/api/v1/transfer/1",
            "/api/v1/payment/history",
            "/api/v1/reports",
            "/api/v1/cards"
    })
    void regularUserIsForbidden(String path) throws Exception {
        assertThat(statusOf(path, bearer(createUser()))).isEqualTo(403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/user", "/api/v1/profile", "/api/v1/transaction", "/api/v1/transfer",
            "/api/v1/payment/history", "/api/v1/reports", "/api/v1/cards"})
    void adminCanList(String path) throws Exception {
        assertThat(statusOf(path, bearer(createUser(Role.ADMIN_ROLE)))).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/transaction/1", "/api/v1/transfer/1"})
    void adminPassesAuthorizationOnLookups(String path) throws Exception {
        // no such record in the test DB, so anything but 403 means the admin got through
        assertThat(statusOf(path, bearer(createUser(Role.ADMIN_ROLE)))).isNotEqualTo(403);
    }

    // T-166: no list returns a whole table
    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/user", "/api/v1/profile", "/api/v1/transaction", "/api/v1/transfer",
            "/api/v1/payment/history", "/api/v1/reports", "/api/v1/cards",
            "/api/v1/transaction/between?start=01-01-2020&end=01-01-2030"})
    void listsComeInPages(String path) throws Exception {
        String admin = bearer(createUser(Role.ADMIN_ROLE));
        String and = path + (path.contains("?") ? "&" : "?");
        mockMvc.perform(get(path).header("Authorization", admin))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.hasNext").isBoolean());
        assertThat(statusOf(and + "size=51", admin)).isEqualTo(400);
        assertThat(statusOf(and + "size=0", admin)).isEqualTo(400);
        assertThat(statusOf(and + "page=-1", admin)).isEqualTo(400);
    }

    @Test
    void newestFirstOnePageAfterAnother() throws Exception {
        User older = createUser();
        User newer = createUser(Role.ADMIN_ROLE);
        String admin = bearer(newer);
        mockMvc.perform(get("/api/v1/user?size=1").header("Authorization", admin))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].email").value(newer.getEmail()))
                .andExpect(jsonPath("$.data.hasNext").value(true));
        mockMvc.perform(get("/api/v1/user?size=1&page=1").header("Authorization", admin))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.items[0].email").value(older.getEmail()));
    }

    private int statusOf(String path, String authorization) throws Exception {
        return mockMvc.perform(get(path).header("Authorization", authorization)).andReturn().getResponse().getStatus();
    }
}
