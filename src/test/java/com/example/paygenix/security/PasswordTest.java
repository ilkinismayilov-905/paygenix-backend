package com.example.paygenix.security;

import com.example.paygenix.entity.User;
import com.example.paygenix.support.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

// T-155: resetting a forgotten password with an emailed code, and changing it with the current one.
@TestPropertySource(properties = "CODE_MAIL_IP_MAX=20")
class PasswordTest extends IntegrationTest {

    private static final String NEW_PASSWORD = "another-long-password";
    private static final AtomicInteger NEXT_IP = new AtomicInteger(1);
    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");

    @MockitoBean JavaMailSender mailSender;
    @Autowired StringRedisTemplate redis;
    private final List<SimpleMailMessage> mails = new CopyOnWriteArrayList<>();

    @BeforeEach
    void collectMails() {
        doAnswer(call -> mails.add(call.getArgument(0))).when(mailSender).send(any(SimpleMailMessage.class));
    }

    @Test
    void aResetSetsThePasswordAndSignsOutEveryDevice() throws Exception {
        User user = createUser();
        String token = bearer(user);
        String flowId = start(user.getEmail());

        confirm(flowId, codeFor(user), NEW_PASSWORD).andExpect(status().isOk());

        login(user, PASSWORD).andExpect(status().isUnauthorized());
        login(user, NEW_PASSWORD).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", token)).andExpect(status().isUnauthorized());
        assertThat(mailTo(user, "password was changed").getText()).doesNotContain(NEW_PASSWORD);
    }

    @Test
    void aResetLiftsTheLoginLock() throws Exception {
        User user = createUser();
        for (int i = 0; i < 5; i++) {
            login(user, "wrong-password").andExpect(status().isUnauthorized());
        }
        login(user, PASSWORD).andExpect(status().isTooManyRequests());

        confirm(start(user.getEmail()), codeFor(user), NEW_PASSWORD).andExpect(status().isOk());

        login(user, NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void anUnknownEmailGetsTheSameAnswersButNoMail() throws Exception {
        String unknown = UUID.randomUUID() + "@example.test";
        confirm(start(unknown), "123456", NEW_PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OTP"));

        User real = createUser(); // its mail goes through the same queue, so the unknown one's would be there by now
        start(real.getEmail());
        codeFor(real);
        assertThat(mails).noneMatch(m -> unknown.equals(m.getTo()[0]));
    }

    @Test
    void aGoogleAccountIsToldToUseGoogleAndGetsNoCode() throws Exception {
        User user = googleUser();
        String flowId = start(user.getEmail());

        assertThat(mailTo(user, "sign in with Google").getText()).doesNotContainPattern(CODE);
        confirm(flowId, "123456", NEW_PASSWORD).andExpect(jsonPath("$.code").value("INVALID_OTP"));
    }

    // a slow answer for registered emails only would tell them apart
    @Test
    void theAnswerDoesNotWaitForTheMailServer() throws Exception {
        CountDownLatch answered = new CountDownLatch(1);
        CountDownLatch sentAfterTheAnswer = new CountDownLatch(1);
        doAnswer(call -> {
            if (answered.await(10, TimeUnit.SECONDS)) sentAfterTheAnswer.countDown();
            return null;
        }).when(mailSender).send(any(SimpleMailMessage.class));

        start(createUser().getEmail());
        answered.countDown();

        assertThat(sentAfterTheAnswer.await(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void fiveWrongCodesEndTheReset() throws Exception {
        User user = createUser();
        String flowId = start(user.getEmail());
        String code = codeFor(user);
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 5; i++) {
            confirm(flowId, wrong, NEW_PASSWORD).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_OTP"));
        }

        confirm(flowId, code, NEW_PASSWORD).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_ATTEMPTS"));
        login(user, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aCodeWorksOnceAndOnlyUntilANewerOneIsSent() throws Exception {
        User user = createUser();
        String first = start(user.getEmail());
        String firstCode = codeFor(user);
        mails.clear();
        aMinutePasses(user.getEmail());
        String second = start(user.getEmail());
        String secondCode = codeFor(user);

        confirm(first, firstCode, NEW_PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OTP_EXPIRED"));
        confirm(second, secondCode, NEW_PASSWORD).andExpect(status().isOk());
        confirm(second, secondCode, "a-third-password").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OTP_EXPIRED"));
    }

    @Test
    void aCodeSentToAnAddressTheAccountNoLongerHasIsRefused() throws Exception {
        User user = createUser();
        String flowId = start(user.getEmail());
        String code = codeFor(user);
        jdbc.update("UPDATE users SET email = ? WHERE id = ?", UUID.randomUUID() + "@example.test", user.getId());

        confirm(flowId, code, NEW_PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OTP"));
    }

    @Test
    void codesAreLimitedPerMinuteAndPerDay() throws Exception {
        for (String email : List.of(createUser().getEmail(), UUID.randomUUID() + "@example.test")) {
            start(email);
            startFrom(email, freshIp()).andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("OTP_SEND_TOO_FREQUENT"));
            for (int i = 2; i <= 5; i++) {
                aMinutePasses(email);
                start(email);
            }
            aMinutePasses(email);
            startFrom(email, freshIp()).andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("PASSWORD_RESET_LIMIT"))
                    .andExpect(header().string("Retry-After", matchesPattern("[1-9][0-9]{4}")));
        }
    }

    @Test
    void codesAreLimitedPerAddress() throws Exception {
        String ip = freshIp();
        for (int i = 0; i < 20; i++) {
            startFrom(UUID.randomUUID() + "@example.test", ip).andExpect(status().isOk());
        }
        startFrom(UUID.randomUUID() + "@example.test", ip).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PASSWORD_RESET_LIMIT"));
    }

    // PIN recovery asks for an emailed code and the password; right after a reset the mailbox alone would give both
    @Test
    void aForgottenPinCannotBeRecoveredForADayAfterAReset() throws Exception {
        User user = createUser();
        String pinFlow = JsonPath.read(mockMvc.perform(post("/api/v1/change-pin").header("Authorization", bearer(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.data.flowId");
        String pinCode = codeFor(user);
        json(post("/api/v1/change-pin/" + pinFlow + "/otp").header("Authorization", bearer(user)),
                "{\"otp\":\"" + pinCode + "\"}").andExpect(status().isOk());
        mails.clear();
        confirm(start(user.getEmail()), codeFor(user), NEW_PASSWORD).andExpect(status().isOk());
        String token = bearer(user);

        mockMvc.perform(post("/api/v1/change-pin").header("Authorization", token)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_RECOVERY_ON_HOLD"))
                .andExpect(header().string("Retry-After", matchesPattern("8[56][0-9]{3}")));
        json(post("/api/v1/change-pin/" + pinFlow + "/reauth").header("Authorization", token),
                "{\"password\":\"" + NEW_PASSWORD + "\"}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_RECOVERY_ON_HOLD"));
        json(put("/api/v1/change-pin").header("Authorization", token),
                "{\"currentPin\":\"" + PIN + "\",\"newPin\":\"654321\",\"reEnterNewPin\":\"654321\"}")
                .andExpect(status().isOk()); // knowing the current PIN is still enough
    }

    @Test
    void changingThePasswordSignsOutTheOtherDevicesOnly() throws Exception {
        User user = createUser();
        String here = bearer(user);
        String elsewhere = bearer(user);

        change(here, PASSWORD, NEW_PASSWORD).andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", here)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", elsewhere)).andExpect(status().isUnauthorized());
        login(user, PASSWORD).andExpect(status().isUnauthorized());
        login(user, NEW_PASSWORD).andExpect(status().isOk());
        mailTo(user, "password was changed");
    }

    @Test
    void changingNeedsTheCurrentPasswordWithinTheLoginLimit() throws Exception {
        User user = createUser();
        String token = bearer(user);
        for (int i = 0; i < 5; i++) {
            change(token, "wrong-password", NEW_PASSWORD).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));
        }
        change(token, PASSWORD, NEW_PASSWORD).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));
    }

    @Test
    void theNewPasswordMustDifferFromTheCurrentOne() throws Exception {
        change(bearer(createUser()), PASSWORD, PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_UNCHANGED"));
    }

    @Test
    void aGoogleAccountHasNoPasswordToChange() throws Exception {
        change(bearer(googleUser()), PASSWORD, NEW_PASSWORD).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PASSWORD_NOT_SET"));
    }

    @Test
    void newPasswordsFollowTheSignUpRules() throws Exception {
        String token = bearer(createUser());
        for (String bad : List.of("short", "        ", "ə".repeat(37))) {
            confirm(UUID.randomUUID().toString(), "123456", bad).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
            change(token, PASSWORD, bad).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
    }

    private String start(String email) throws Exception {
        return JsonPath.read(startFrom(email, freshIp()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data");
    }

    private ResultActions startFrom(String email, String ip) throws Exception {
        return json(post("/api/v1/auth/password-reset").with(request -> {
            request.setRemoteAddr(ip);
            return request;
        }), "{\"email\":\"" + email + "\"}");
    }

    private ResultActions confirm(String flowId, String otp, String password) throws Exception {
        return json(post("/api/v1/auth/password-reset/" + flowId),
                "{\"otp\":\"" + otp + "\",\"newPassword\":\"" + password + "\"}");
    }

    private ResultActions change(String token, String current, String password) throws Exception {
        return json(put("/api/v1/user/password").header("Authorization", token),
                "{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + password + "\"}");
    }

    private ResultActions login(User user, String password) throws Exception {
        return json(post("/api/v1/auth/login"), "{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + password + "\"}");
    }

    private ResultActions json(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void aMinutePasses(String email) {
        redis.delete("code-mails:cooldown:password-reset:" + email);
    }

    private User googleUser() {
        User user = createUser();
        user.setProvider(User.AuthProvider.GOOGLE);
        user.setPasswordHash(null);
        return userRepository.save(user);
    }

    private String codeFor(User user) throws Exception {
        Matcher code = CODE.matcher(mailTo(user, "code is").getText());
        assertThat(code.find()).isTrue();
        return code.group(1);
    }

    /** The mail to this user whose subject or text contains the words; mails leave on their own threads, so it may take a moment. */
    private SimpleMailMessage mailTo(User user, String words) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            for (SimpleMailMessage mail : mails) {
                if (user.getEmail().equals(mail.getTo()[0]) && (mail.getSubject() + "\n" + mail.getText()).contains(words)) {
                    return mail;
                }
            }
            Thread.sleep(20);
        }
        throw new AssertionError("no mail with '" + words + "' to the user");
    }

    private static String freshIp() {
        int n = NEXT_IP.getAndIncrement();
        return "203.0." + (n >> 8 & 0xff) + "." + (n & 0xff);
    }
}
