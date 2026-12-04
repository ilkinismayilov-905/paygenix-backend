package com.example.paygenix.config;

import com.example.paygenix.entity.OnboardingChangePin;
import com.example.paygenix.entity.User;
import com.example.paygenix.repository.OnboardingChangePinRepository;
import com.example.paygenix.repository.UserRepository;
import com.example.paygenix.security.PinReauthCookie;
import com.example.paygenix.service.OAuthCodeService;
import com.example.paygenix.service.OnboardingChangePinService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.time.Instant;
import java.util.Optional;

// Sends the browser back to the frontend with a one-time code, never with tokens (SEC-9).
@Component
@RequiredArgsConstructor
public class OAuth2SuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final UserRepository userRepository;
    private final OAuthCodeService oAuthCodeService;
    private final PinReauthCookie pinReauthCookie;
    private final OnboardingChangePinRepository changePinRepository;

    @Value("${app.frontend-url}")
    private String frontendUrl;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        // GoogleOidcUserService.loadUser already created the account during authentication
        User user = userRepository.findByProviderAndProviderId(User.AuthProvider.GOOGLE,
                ((OidcUser) authentication.getPrincipal()).getSubject()).orElseThrow();
        // the OAuth2 login left a server session behind; the API itself is stateless
        if (request.getSession(false) != null) {
            request.getSession(false).invalidate();
        }

        Optional<String> pinFlow = pinReauthCookie.read(request);
        if (pinFlow.isPresent()) {
            response.addHeader(HttpHeaders.SET_COOKIE, pinReauthCookie.clear());
            String flowId = pinFlow.get();
            Optional<OnboardingChangePin> active = changePinRepository.findById(flowId)
                    .filter(f -> f.getStep() == OnboardingChangePin.Step.OTP_VERIFIED
                            && f.getCreatedAt().plus(OnboardingChangePinService.FLOW_TTL).isAfter(Instant.now()));
            UriComponentsBuilder pinUrl = UriComponentsBuilder.fromUriString(frontendUrl).path("/settings/pin")
                    .queryParam("flow", flowId);
            // Never fall through to /oauth2/callback while pg_pin_flow is set, even if the flow expired,
            // so a mistyped Google account cannot replace the caller's signed-in session.
            if (active.isEmpty()) {
                pinUrl.queryParam("error", "flow_expired");
            } else if (active.get().getEmail().equalsIgnoreCase(user.getEmail())) {
                pinUrl.queryParam("code", oAuthCodeService.issuePinReauth(user.getId(), flowId));
            } else {
                pinUrl.queryParam("error", "wrong_google_account");
            }
            getRedirectStrategy().sendRedirect(request, response, pinUrl.build().toUriString());
            return;
        }

        String targetUrl = UriComponentsBuilder.fromUriString(frontendUrl).path("/oauth2/callback")
                .queryParam("code", oAuthCodeService.issue(user.getId()))
                .build().toUriString();
        getRedirectStrategy().sendRedirect(request, response, targetUrl);
    }
}
