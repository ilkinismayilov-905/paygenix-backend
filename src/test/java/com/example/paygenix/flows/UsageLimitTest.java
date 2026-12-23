package com.example.paygenix.flows;

import com.example.paygenix.entity.User;
import com.example.paygenix.support.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// T-156: one user cannot fill the database with cards or problem reports.
class UsageLimitTest extends IntegrationTest {

    @Test
    void aUserHasAtMostTenOpenCardsAndClosingOneMakesRoom() throws Exception {
        String token = bearer(createUser());
        int id = 0;
        for (int i = 0; i < 10; i++) {
            id = JsonPath.read(issue(token).andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString(), "$.data.card.id");
        }
        issue(token).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CARD_LIMIT"));

        close(token, id);
        issue(token).andExpect(status().isCreated());
    }

    @Test
    void parallelRequestsCannotPassTheCardLimit() throws Exception {
        User user = createUser();
        String token = bearer(user);
        for (int i = 0; i < 8; i++) {
            issue(token).andExpect(status().isCreated());
        }
        List<Future<Integer>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            for (int i = 0; i < 6; i++) {
                answers.add(pool.submit(() -> issue(token).andReturn().getResponse().getStatus()));
            }
        }
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> answer : answers) {
            statuses.add(answer.get());
        }
        assertThat(statuses).containsExactlyInAnyOrder(201, 201, 409, 409, 409, 409);
        assertThat(cardRepository.findByOwnerId(user.getId())).hasSize(10);
    }

    @Test
    void openingAndClosingCardsIsLimitedPerDay() throws Exception {
        String token = bearer(createUser());
        for (int i = 0; i < 20; i++) {
            close(token, JsonPath.read(issue(token).andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString(), "$.data.card.id"));
        }
        issue(token).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("CARD_ISSUE_LIMIT"))
                .andExpect(header().string("Retry-After", matchesPattern("[1-9][0-9]{4}")));
    }

    @Test
    void aUserSendsAtMostTenReportsADay() throws Exception {
        String token = bearer(createUser());
        for (int i = 0; i < 10; i++) {
            report(token).andExpect(status().isCreated());
        }
        report(token).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PROBLEM_REPORT_LIMIT"))
                .andExpect(header().string("Retry-After", matchesPattern("[1-9][0-9]{4}")));
        report(bearer(createUser())).andExpect(status().isCreated());
    }

    private ResultActions issue(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/cards").header("Authorization", token)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"AZN\"}"));
    }

    private void close(String token, int id) throws Exception {
        mockMvc.perform(delete("/api/v1/cards/" + id).header("Authorization", token)).andExpect(status().is2xxSuccessful());
    }

    private ResultActions report(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/reports").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"category\":\"CARD_NOT_WORKING\",\"message\":\"Declined\"}"));
    }
}
