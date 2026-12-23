package com.example.paygenix.flows;

import com.example.paygenix.entity.User;
import com.example.paygenix.phone.OperatorResult;
import com.example.paygenix.phone.PhoneTopUpProvider;
import com.example.paygenix.service.PaymentReconciliation;
import com.example.paygenix.support.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T-144: a phone payment holds the amount, calls the operator with no transaction open, then settles or releases;
 * an unknown answer stays held until a retry or PaymentReconciliation knows more. Mock operator numbers:
 * ...999 never delivers and never answers, ...998 delivers but its answer is lost, ...000 is refused.
 */
class PhonePaymentReservationTest extends IntegrationTest {

    @Autowired PaymentReconciliation reconciliation;
    @Value("${spring.datasource.hikari.maximum-pool-size}") int poolSize;
    @MockitoSpyBean PhoneTopUpProvider operator; // the real mock operator unless a test says otherwise

    @Test
    void aDeliveredPaymentMovesTheHoldToThePayout() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234567", "10.00");
        confirm(p, flow, UUID.randomUUID().toString()).andExpect(status().isOk()).andExpect(jsonPath("$.data.amount").value("10.00"));
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.05"); // 0.5% cashback
        assertThat(statusOf(flow)).isEqualTo("COMPLETED");
        assertThat(holdOf(flow)).isEqualByComparingTo("0");
        assertBooksBalanced();
    }

    @Test
    void anUnansweredPaymentStaysHeldThenReconciliationReturnsIt() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234999", "10.00");
        String key = UUID.randomUUID().toString();
        confirm(p, flow, key).andExpect(status().isGatewayTimeout()).andExpect(jsonPath("$.code").value("PROVIDER_TIMEOUT"));
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.00");
        assertThat(statusOf(flow)).isEqualTo("PROCESSING");
        assertThat(holdOf(flow)).isEqualByComparingTo("10.00");

        // a retry with the same key asks again with the same reference: nothing is held twice
        String reference = referenceOf(flow);
        confirm(p, flow, key).andExpect(status().isGatewayTimeout());
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.00");
        assertThat(referenceOf(flow)).isEqualTo(reference);

        // too recent: an answer may still be on its way
        reconciliation.reconcile();
        assertThat(statusOf(flow)).isEqualTo("PROCESSING");

        jdbc.update("UPDATE payment_onboarding SET reserved_at = now() - interval '3 minutes' WHERE id = ?", flow);
        reconciliation.reconcile();
        assertThat(statusOf(flow)).isEqualTo("PENDING");
        assertThat(balanceOf(p.card)).isEqualByComparingTo("100.00");
        assertThat(holdOf(flow)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE reference = ? AND kind = 'PAYMENT_RELEASE'",
                Integer.class, reference)).isEqualTo(2);
        assertBooksBalanced();
    }

    @Test
    void aRetryAfterALostAnswerCompletesThePaymentOnce() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234998", "10.00");
        String key = UUID.randomUUID().toString();
        confirm(p, flow, key).andExpect(status().isGatewayTimeout());
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.00");

        confirm(p, flow, key).andExpect(status().isOk());
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.05");
        assertThat(statusOf(flow)).isEqualTo("COMPLETED");
        // the same key now replays the result; another key is told it is done
        confirm(p, flow, key).andExpect(status().isOk());
        confirm(p, flow, UUID.randomUUID().toString()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_ALREADY_PROCESSED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transactions WHERE transaction_id = ?",
                Integer.class, referenceOf(flow))).isEqualTo(1);
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.05");
        assertBooksBalanced();
    }

    @Test
    void reconciliationSettlesADeliveredPaymentNobodyRetried() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234998", "20.00");
        confirm(p, flow, UUID.randomUUID().toString()).andExpect(status().isGatewayTimeout());
        jdbc.update("UPDATE payment_onboarding SET reserved_at = now() - interval '3 minutes' WHERE id = ?", flow);

        reconciliation.reconcile();
        assertThat(statusOf(flow)).isEqualTo("COMPLETED");
        assertThat(balanceOf(p.card)).isEqualByComparingTo("80.10");
        assertThat(holdOf(flow)).isEqualByComparingTo("0");
        reconciliation.reconcile(); // nothing left to do
        assertThat(balanceOf(p.card)).isEqualByComparingTo("80.10");
        assertBooksBalanced();
    }

    @Test
    void aRefusedNumberGetsTheHeldAmountBackAtOnce() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234000", "10.00");
        confirm(p, flow, UUID.randomUUID().toString()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PHONE_TOPUP_REJECTED"));
        assertThat(balanceOf(p.card)).isEqualByComparingTo("100.00");
        assertThat(statusOf(flow)).isEqualTo("PENDING");
        // shown in the card's activity: the payment and its return
        mockMvc.perform(get("/api/v1/cards/me/activity")
                        .header("Authorization", bearer(p.user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.kind == 'PAYMENT_RELEASE')]").exists());
        assertBooksBalanced();
    }

    // T-153: two confirms share one reservation; both hear "refused", but the held amount goes back once
    @Test
    void parallelConfirmsOfARefusedNumberReturnTheHoldOnce() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234000", "10.00");
        CyclicBarrier bothAtTheOperator = new CyclicBarrier(2);
        doAnswer(call -> {
            bothAtTheOperator.await(20, TimeUnit.SECONDS);
            return OperatorResult.NOT_DELIVERED;
        }).when(operator).topUp(any(), any(), any(), any());

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Integer> first = pool.submit(() -> statusCodeOf(p, flow));
            Future<Integer> second = pool.submit(() -> statusCodeOf(p, flow));
            assertThat(List.of(first.get(), second.get())).containsOnly(422);
        }
        assertThat(balanceOf(p.card)).isEqualByComparingTo("100.00");
        assertThat(holdOf(flow)).isEqualByComparingTo("0");
        assertBooksBalanced();
    }

    // T-153: reconciliation returns the hold while a retry is still at the operator, which then reports a delivery
    @Test
    void aDeliveryReportedAfterTheReleaseIsFlaggedNotSettled() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234999", "10.00");
        confirm(p, flow, UUID.randomUUID().toString()).andExpect(status().isGatewayTimeout());
        jdbc.update("UPDATE payment_onboarding SET reserved_at = now() - interval '3 minutes' WHERE id = ?", flow);
        doAnswer(call -> {
            // its own thread, as the scheduler runs it: the request's transaction and session are not shared
            Thread scheduler = new Thread(reconciliation::reconcile);
            scheduler.start();
            scheduler.join();
            return OperatorResult.DELIVERED;
        }).when(operator).topUp(any(), any(), any(), any());

        confirm(p, flow, UUID.randomUUID().toString()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_NEEDS_REVIEW"));
        assertThat(balanceOf(p.card)).isEqualByComparingTo("100.00"); // no cashback either
        assertThat(holdOf(flow)).isEqualByComparingTo("0");
        assertBooksBalanced();
    }

    // T-153: as many confirms as the pool has connections wait for the operator; other users are not affected
    @Test
    void waitingForTheOperatorHoldsNoDatabaseConnection() throws Exception {
        List<Payer> payers = new ArrayList<>();
        List<String> flows = new ArrayList<>();
        for (int i = 0; i < poolSize; i++) {
            Payer p = payer("20.00");
            payers.add(p);
            flows.add(initiate(p, "+994501234567", "10.00"));
        }
        String someoneElse = bearer(createUser());
        CountDownLatch waiting = new CountDownLatch(poolSize);
        CountDownLatch answer = new CountDownLatch(1);
        doAnswer(call -> {
            waiting.countDown();
            answer.await(30, TimeUnit.SECONDS);
            return OperatorResult.UNKNOWN;
        }).when(operator).topUp(any(), any(), any(), any());

        try (ExecutorService pool = Executors.newFixedThreadPool(poolSize)) {
            for (int i = 0; i < poolSize; i++) {
                Payer p = payers.get(i);
                String flow = flows.get(i);
                pool.submit(() -> statusCodeOf(p, flow));
            }
            try {
                assertThat(waiting.await(20, TimeUnit.SECONDS)).isTrue();
                mockMvc.perform(get("/api/v1/cards/me").header("Authorization", someoneElse)).andExpect(status().isOk());
            } finally {
                answer.countDown();
            }
        }
    }

    @Test
    void aCardWithAHeldPaymentCannotBeClosed() throws Exception {
        Payer p = payer("10.00");
        String flow = initiate(p, "+994501234999", "10.00");
        confirm(p, flow, UUID.randomUUID().toString()).andExpect(status().isGatewayTimeout());
        assertThat(balanceOf(p.card)).isEqualByComparingTo("0.00");
        mockMvc.perform(delete("/api/v1/cards/" + cardOf(p.card).getId()).header("Authorization", bearer(p.user)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CARD_HAS_BALANCE"));
    }

    @Test
    void aSecondConfirmWhileTheFirstRunsIsBusyAndADeadOneIsTakenOver() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234567", "10.00");
        String key = UUID.randomUUID().toString();
        // what a request that is still running (or died) leaves: the claim, no response yet
        jdbc.update("INSERT INTO idempotency_keys (user_id, idem_key, request_hash, response_body) VALUES (?, ?, ?, '')",
                p.user.getId(), key, panService.hmac("idempotency:payment-confirm|" + flow));
        confirm(p, flow, key).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RESOURCE_BUSY"));
        assertThat(balanceOf(p.card)).isEqualByComparingTo("100.00");

        jdbc.update("UPDATE idempotency_keys SET created_at = now() - interval '6 minutes' WHERE user_id = ? AND idem_key = ?",
                p.user.getId(), key);
        confirm(p, flow, key).andExpect(status().isOk());
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.05");
    }

    @Test
    void aFailedConfirmGivesItsKeyBack() throws Exception {
        Payer p = payer("100.00");
        String flow = initiate(p, "+994501234567", "10.00");
        String key = UUID.randomUUID().toString();
        confirmWithPin(p, flow, key, "000000").andExpect(status().isForbidden());
        confirm(p, flow, key).andExpect(status().isOk());
        assertThat(balanceOf(p.card)).isEqualByComparingTo("90.05");
    }

    private int statusCodeOf(Payer p, String flow) throws Exception {
        return confirm(p, flow, UUID.randomUUID().toString()).andReturn().getResponse().getStatus();
    }

    private record Payer(User user, String card) {
    }

    private Payer payer(String balance) throws Exception {
        User user = createUser();
        String card = issueCard(user, "AZN");
        setBalance(card, balance);
        return new Payer(user, card);
    }

    private String initiate(Payer p, String phone, String amount) throws Exception {
        String body = mockMvc.perform(post("/api/v1/payment/initiate").header("Authorization", bearer(p.user))
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneNumber\":\"" + phone + "\",\"fromCardId\":" + cardOf(p.card).getId()
                                + ",\"amount\":\"" + amount + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data");
    }

    private ResultActions confirm(Payer p, String flow, String key) throws Exception {
        return confirmWithPin(p, flow, key, PIN);
    }

    private ResultActions confirmWithPin(Payer p, String flow, String key, String pin) throws Exception {
        return mockMvc.perform(post("/api/v1/payment/confirm").header("Authorization", bearer(p.user)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"flowId\":\"" + flow + "\",\"pin\":\"" + pin + "\"}"));
    }

    private String statusOf(String flow) {
        return jdbc.queryForObject("SELECT payment_status FROM payment_onboarding WHERE id = ?", String.class, flow);
    }

    private String referenceOf(String flow) {
        return jdbc.queryForObject("SELECT operator_reference FROM payment_onboarding WHERE id = ?", String.class, flow);
    }

    // what PAYMENT_HOLD still holds for this flow's reservation
    private BigDecimal holdOf(String flow) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(e.amount), 0) FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id
                WHERE a.code = 'PAYMENT_HOLD' AND e.reference = ?""", BigDecimal.class, referenceOf(flow));
    }
}
