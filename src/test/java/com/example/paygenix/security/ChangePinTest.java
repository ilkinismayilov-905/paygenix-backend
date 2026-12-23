package com.example.paygenix.security;

import com.example.paygenix.config.OAuth2FailureHandler;
import com.example.paygenix.config.OAuth2SuccessHandler;
import com.example.paygenix.dto.request.ChangePinReauthRequest;
import com.example.paygenix.dto.request.DirectChangePinRequest;
import com.example.paygenix.dto.request.RevokeSessionsTokenRequest;
import com.example.paygenix.dto.response.JwtTokenResponse;
import com.example.paygenix.entity.User;
import com.example.paygenix.service.EmailService;
import com.example.paygenix.service.GoogleOidcUserService;
import com.example.paygenix.service.OAuthCodeService;
import com.example.paygenix.service.PinValidationService;
import com.example.paygenix.support.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// T-139: normal PIN change requires the current PIN; forgot-PIN requires email code + password or Google re-auth,
// clears the PIN lock, and both paths send a PIN-changed email with a one-time sign-out-everywhere link.
class ChangePinTest extends IntegrationTest {

    @MockitoBean EmailService emailService;
    @Autowired StringRedisTemplate redis;
    @Autowired PinValidationService pinValidationService;
    @Autowired GoogleOidcUserService googleOidcUserService;
    @Autowired OAuth2SuccessHandler oAuth2SuccessHandler;
    @Autowired OAuth2FailureHandler oAuth2FailureHandler;
    @Autowired OAuthCodeService oAuthCodeService;

    // T-161: a stolen session could set the first PIN of a Google account without its owner noticing
    @Test
    void settingTheFirstPinTellsTheOwnerWithASignOutEverywhereLink() throws Exception {
        User user = createUser();
        user.setPinHash(null);
        userRepository.save(user);
        JwtTokenResponse phone = sessionService.start(user, "phone");
        String body = "{\"pin\":\"" + PIN + "\"}";

        mockMvc.perform(post("/api/v1/user/pin").header("Authorization", "Bearer " + phone.token())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());

        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(emailService, timeout(5000)).sendFirstPinSet(eq(user.getEmail()), link.capture());
        String token = UriComponentsBuilder.fromUriString(link.getValue()).build().getQueryParams().getFirst("token");
        mockMvc.perform(post("/api/v1/auth/sessions/revoke-by-token").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + phone.token()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void normalChangeChecksCurrentPinAndSendsWorkingSignOutEverywhereLink() throws Exception {
        User user = createUser();
        JwtTokenResponse phone = sessionService.start(user, "phone");
        JwtTokenResponse laptop = sessionService.start(user, "laptop");
        String auth = "Bearer " + phone.token();

        directChange(auth, PIN, "654321", "000000")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PIN_MISMATCH"));
        directChange(auth, PIN, PIN, PIN)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PIN_UNCHANGED"));

        directChange(auth, PIN, "654321", "654321").andExpect(status().isOk());

        transactionTemplate.executeWithoutResult(tx -> pinValidationService.validatePin(user.getId(), "654321"));

        ArgumentCaptor<String> linkCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService, timeout(5000)).sendPinChanged(eq(user.getEmail()), linkCaptor.capture());
        String link = linkCaptor.getValue();
        assertThat(link).startsWith("http://localhost:3000/security/sign-out?token=");
        String token = UriComponentsBuilder.fromUriString(link).build().getQueryParams().getFirst("token");

        mockMvc.perform(post("/api/v1/auth/sessions/revoke-by-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\"}"))
                .andExpect(status().isOk());

        assertThat(mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + phone.token()))
                .andReturn().getResponse().getStatus()).isIn(302, 401);
        assertThat(mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + laptop.token()))
                .andReturn().getResponse().getStatus()).isIn(302, 401);
    }

    @Test
    void fiveWrongCurrentPinsLockPinChecks() throws Exception {
        User user = createUser();
        String auth = bearer(user);

        for (int i = 1; i <= 4; i++) {
            directChange(auth, "000000", "654321", "654321")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INVALID_PIN"));
        }
        directChange(auth, "000000", "654321", "654321")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PIN_LOCKED"))
                .andExpect(header().exists("Retry-After"));
        // while locked even the right PIN is refused on normal change
        directChange(auth, PIN, "654321", "654321")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PIN_LOCKED"));
    }

    @Test
    void forgotPinRequiresEmailCodeAndPasswordAndClearsPinLock() throws Exception {
        User user = createUser();
        String auth = bearer(user);
        redis.opsForValue().set("pin:failures:" + user.getId(), "5", Duration.ofMinutes(15));

        String startBody = mockMvc.perform(post("/api/v1/change-pin").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reauth").value("PASSWORD"))
                .andReturn().getResponse().getContentAsString();
        String flowId = JsonPath.read(startBody, "$.data.flowId");

        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/otp").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"" + sentOtp(user.getEmail()) + "\"}"))
                .andExpect(status().isOk());

        // OTP alone cannot skip password re-authentication
        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/pin").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPin\":\"246810\",\"reEnterNewPin\":\"246810\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STEP"));

        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/reauth").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"wrong-password\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));

        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/reauth").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/pin").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPin\":\"246810\",\"reEnterNewPin\":\"246810\"}"))
                .andExpect(status().isOk());

        // lock cleared: the new PIN works right away
        transactionTemplate.executeWithoutResult(tx -> pinValidationService.validatePin(user.getId(), "246810"));
        verify(emailService, timeout(5000)).sendPinChanged(eq(user.getEmail()), ArgumentCaptor.forClass(String.class).capture());
    }

    @Test
    void forgotPinPasswordGuessingRespectsLoginLockout() throws Exception {
        User user = createUser();
        String auth = bearer(user);

        String startBody = mockMvc.perform(post("/api/v1/change-pin").header("Authorization", auth))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String flowId = JsonPath.read(startBody, "$.data.flowId");

        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/otp").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"" + sentOtp(user.getEmail()) + "\"}"))
                .andExpect(status().isOk());

        for (int i = 1; i <= 5; i++) {
            mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/reauth").header("Authorization", auth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"password\":\"wrong-password\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));
        }
        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/reauth").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("LOGIN_LOCKED"));
    }

    @Test
    void googleUserRecoversPinViaGoogleReauthAndDomainSeparatedCode() throws Exception {
        String sub = UUID.randomUUID().toString();
        OidcUser oidc = google(sub, sub + "@gmail.test");
        User googleUser = googleOidcUserService.findOrCreate(oidc);
        String auth = bearer(googleUser);

        // before a first PIN is set, both paths say PIN_NOT_SET
        directChange(auth, PIN, "654321", "654321").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_NOT_SET"));
        mockMvc.perform(post("/api/v1/change-pin").header("Authorization", auth))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PIN_NOT_SET"));

        mockMvc.perform(post("/api/v1/user/pin").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"pin\":\"" + PIN + "\"}"))
                .andExpect(status().isOk());
        redis.opsForValue().set("pin:failures:" + googleUser.getId(), "5", Duration.ofMinutes(15));

        String startBody = mockMvc.perform(post("/api/v1/change-pin").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reauth").value("GOOGLE"))
                .andReturn().getResponse().getContentAsString();
        String flowId = JsonPath.read(startBody, "$.data.flowId");

        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/otp").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"otp\":\"" + sentOtp(googleUser.getEmail()) + "\"}"))
                .andExpect(status().isOk());

        MockHttpServletResponse prep = mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/reauth/google")
                        .header("Authorization", auth))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(prep.getHeader("Set-Cookie")).contains(PinReauthCookie.NAME + "=" + flowId,
                "Path=/login/oauth2", "HttpOnly", "SameSite=Lax");

        // signing into a different Google account during the redirect keeps the session safe and flags the mismatch
        String otherSub = UUID.randomUUID().toString();
        OidcUser wrongOidc = google(otherSub, otherSub + "@gmail.test");
        googleOidcUserService.findOrCreate(wrongOidc);
        MockHttpServletRequest wrongReq = new MockHttpServletRequest();
        wrongReq.setCookies(new Cookie(PinReauthCookie.NAME, flowId));
        MockHttpServletResponse wrongRes = new MockHttpServletResponse();
        oAuth2SuccessHandler.onAuthenticationSuccess(wrongReq, wrongRes, new TestingAuthenticationToken(wrongOidc, null));
        assertThat(wrongRes.getRedirectedUrl())
                .isEqualTo("http://localhost:3000/settings/pin?flow=" + flowId + "&error=wrong_google_account");

        // an expired or missing flow never falls back to /oauth2/callback (which would replace the signed-in session)
        String missingFlowId = UUID.randomUUID().toString();
        MockHttpServletRequest expiredReq = new MockHttpServletRequest();
        expiredReq.setCookies(new Cookie(PinReauthCookie.NAME, missingFlowId));
        MockHttpServletResponse expiredRes = new MockHttpServletResponse();
        oAuth2SuccessHandler.onAuthenticationSuccess(expiredReq, expiredRes, new TestingAuthenticationToken(wrongOidc, null));
        assertThat(expiredRes.getRedirectedUrl())
                .isEqualTo("http://localhost:3000/settings/pin?flow=" + missingFlowId + "&error=flow_expired");

        // an unregistered Google account during PIN re-auth is refused without creating a new user row
        String brandNewSub = UUID.randomUUID().toString();
        String brandNewEmail = brandNewSub + "@gmail.test";
        MockHttpServletRequest oidcReq = new MockHttpServletRequest();
        oidcReq.setCookies(new Cookie(PinReauthCookie.NAME, flowId));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(oidcReq));
        try {
            OAuth2AuthenticationException unknownGoogle = catchThrowableOfType(OAuth2AuthenticationException.class,
                    () -> googleOidcUserService.findOrCreate(google(brandNewSub, brandNewEmail)));
            assertThat(unknownGoogle).isNotNull();
            assertThat(unknownGoogle.getError().getErrorCode()).isEqualTo(GoogleOidcUserService.WRONG_GOOGLE_ACCOUNT);
            assertThat(userRepository.existsByEmail(brandNewEmail)).isFalse();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }

        // OAuth failure during reauth returns to /settings/pin with the error
        MockHttpServletRequest failReq = new MockHttpServletRequest();
        failReq.setCookies(new Cookie(PinReauthCookie.NAME, flowId));
        MockHttpServletResponse failRes = new MockHttpServletResponse();
        oAuth2FailureHandler.onAuthenticationFailure(failReq, failRes,
                new OAuth2AuthenticationException(new OAuth2Error("access_denied")));
        assertThat(failRes.getRedirectedUrl())
                .isEqualTo("http://localhost:3000/settings/pin?flow=" + flowId + "&error=oauth_failed");

        // matching Google account gets a one-time PIN-reauth code
        MockHttpServletRequest okReq = new MockHttpServletRequest();
        okReq.setCookies(new Cookie(PinReauthCookie.NAME, flowId));
        MockHttpServletResponse okRes = new MockHttpServletResponse();
        oAuth2SuccessHandler.onAuthenticationSuccess(okReq, okRes, new TestingAuthenticationToken(oidc, null));
        String redirect = okRes.getRedirectedUrl();
        assertThat(redirect).startsWith("http://localhost:3000/settings/pin?flow=" + flowId + "&code=");
        String reauthCode = UriComponentsBuilder.fromUriString(redirect).build().getQueryParams().getFirst("code");

        // domain separation: PIN-reauth code cannot start a session, and a login OAuth code cannot satisfy PIN reauth
        mockMvc.perform(post("/api/v1/auth/oauth/exchange").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + reauthCode + "\"}"))
                .andExpect(status().isUnauthorized());
        String loginCode = oAuthCodeService.issue(googleUser.getId());
        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/reauth").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oauthCode\":\"" + loginCode + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVALID_REAUTH"));

        // re-issue after the failed exchange attempt did not consume the PIN-reauth key
        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/reauth").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oauthCode\":\"" + reauthCode + "\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/change-pin/" + flowId + "/pin").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPin\":\"369258\",\"reEnterNewPin\":\"369258\"}"))
                .andExpect(status().isOk());

        transactionTemplate.executeWithoutResult(tx -> pinValidationService.validatePin(googleUser.getId(), "369258"));
    }

    @Test
    void requestRecordsDoNotPrintSecretsInToString() {
        assertThat(new DirectChangePinRequest("123456", "654321", "654321").toString())
                .doesNotContain("123456", "654321");
        assertThat(new ChangePinReauthRequest("s3cret-pw", "oauth-secret").toString())
                .doesNotContain("s3cret-pw", "oauth-secret");
        assertThat(new RevokeSessionsTokenRequest("revoke-secret").toString())
                .doesNotContain("revoke-secret");
    }

    private ResultActions directChange(String auth, String currentPin, String newPin, String repeat) throws Exception {
        return mockMvc.perform(put("/api/v1/change-pin").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPin\":\"" + currentPin + "\",\"newPin\":\"" + newPin
                        + "\",\"reEnterNewPin\":\"" + repeat + "\"}"));
    }

    private String sentOtp(String to) {
        ArgumentCaptor<String> otp = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendOtp(eq(to), otp.capture());
        return otp.getValue();
    }

    private static OidcUser google(String sub, String email) {
        OidcIdToken idToken = OidcIdToken.withTokenValue("id-token")
                .subject(sub)
                .claim("email", email)
                .claim("email_verified", true)
                .claim("name", "Google User")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60))
                .build();
        return new DefaultOidcUser(List.of(), idToken);
    }
}
