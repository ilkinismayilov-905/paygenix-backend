package com.example.paygenix.security;

import com.example.paygenix.entity.User;
import com.example.paygenix.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// T-154: sign-up mails are capped per email and per client address, and a slow mail server holds no database connection.
@TestPropertySource(properties = "CODE_MAIL_IP_MAX=20")
class SignUpMailTest extends IntegrationTest {

    private static final AtomicInteger NEXT = new AtomicInteger(1);

    @MockitoBean JavaMailSender mailSender;
    @Autowired StringRedisTemplate redis;
    @Value("${spring.datasource.hikari.maximum-pool-size}") int poolSize;

    @Test
    void theTwentyFirstMailFromOneAddressIsRefusedAcrossEmails() throws Exception {
        String block = "2001:db8:154:" + Integer.toHexString(NEXT.getAndIncrement());
        for (int i = 1; i <= 20; i++) {
            signUp(randomEmail(), block + "::" + Integer.toHexString(i)).andExpect(status().isOk());
        }
        signUp(randomEmail(), block + ":ffff::1") // same /64
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("SIGN_UP_MAIL_LIMIT"))
                .andExpect(header().string("Retry-After", matchesPattern("[1-9][0-9]{0,3}")));
        signUp(randomEmail(), freshIp()).andExpect(status().isOk());
    }

    @Test
    void theSixthMailInADayToOneEmailIsRefusedWhetherOrNotItIsRegistered() throws Exception {
        for (String email : new String[]{randomEmail(), createUser().getEmail()}) {
            for (int i = 0; i < 5; i++) {
                signUp(email, freshIp()).andExpect(status().isOk());
                redis.delete("code-mails:cooldown:sign-up:" + email); // a minute passes
            }
            signUp(email, freshIp())
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("SIGN_UP_MAIL_LIMIT"))
                    .andExpect(header().string("Retry-After", matchesPattern("[1-9][0-9]{4}")));
        }
    }

    @Test
    void waitingForTheMailServerHoldsNoConnectionDuringSignUp() throws Exception {
        assertOthersAreServedWhileMailsWait(() -> signUp(randomEmail(), freshIp()));
    }

    @Test
    void waitingForTheMailServerHoldsNoConnectionDuringPinRecovery() throws Exception {
        assertOthersAreServedWhileMailsWait(() ->
                mockMvc.perform(post("/api/v1/change-pin").header("Authorization", bearer(createUser()))));
    }

    // the PIN-changed alert: the request does not wait for the mail server at all
    @Test
    void aNoticeAfterAChangeDoesNotDelayTheAnswer() throws Exception {
        String token = bearer(createUser());
        CountDownLatch answered = new CountDownLatch(1);
        CountDownLatch sentAfterTheAnswer = new CountDownLatch(1);
        doAnswer(call -> {
            if (answered.await(10, TimeUnit.SECONDS)) sentAfterTheAnswer.countDown();
            return null;
        }).when(mailSender).send(any(SimpleMailMessage.class));

        mockMvc.perform(put("/api/v1/change-pin").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPin\":\"" + PIN + "\",\"newPin\":\"654321\",\"reEnterNewPin\":\"654321\"}"))
                .andExpect(status().isOk());
        answered.countDown();
        assertThat(sentAfterTheAnswer.await(10, TimeUnit.SECONDS)).isTrue();
    }

    /** As many requests as the pool has connections wait for the mail server; another user's request still works. */
    private void assertOthersAreServedWhileMailsWait(Callable<ResultActions> sendsMail) throws Exception {
        User other = createUser();
        String token = bearer(other);
        CountDownLatch waiting = new CountDownLatch(poolSize);
        CountDownLatch mailServer = new CountDownLatch(1);
        doAnswer(call -> {
            waiting.countDown();
            mailServer.await(30, TimeUnit.SECONDS);
            return null;
        }).when(mailSender).send(any(SimpleMailMessage.class));
        try (ExecutorService pool = Executors.newFixedThreadPool(poolSize)) {
            for (int i = 0; i < poolSize; i++) {
                pool.submit(sendsMail);
            }
            try {
                assertThat(waiting.await(20, TimeUnit.SECONDS)).isTrue();
                mockMvc.perform(get("/api/v1/cards/me").header("Authorization", token)).andExpect(status().isOk());
            } finally {
                mailServer.countDown();
            }
        }
    }

    private ResultActions signUp(String email, String ip) throws Exception {
        return mockMvc.perform(post("/api/v1/onboarding/email").contentType(MediaType.APPLICATION_JSON)
                .with(request -> {
                    request.setRemoteAddr(ip);
                    return request;
                })
                .content("{\"email\":\"" + email + "\"}"));
    }

    private static String randomEmail() {
        return UUID.randomUUID() + "@example.test";
    }

    private static String freshIp() {
        int n = NEXT.getAndIncrement();
        return "198.51." + (n >> 8 & 0xff) + "." + (n & 0xff);
    }
}
