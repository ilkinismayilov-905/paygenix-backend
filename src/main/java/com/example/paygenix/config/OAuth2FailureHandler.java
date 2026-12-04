package com.example.paygenix.config;

import com.example.paygenix.security.PinReauthCookie;
import com.example.paygenix.service.GoogleOidcUserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;

// Sends the browser back to the frontend with a short error code instead of the server's /login page.
@Component
@RequiredArgsConstructor
public class OAuth2FailureHandler extends SimpleUrlAuthenticationFailureHandler {

    private static final Set<String> KNOWN_ERRORS =
            Set.of(GoogleOidcUserService.EMAIL_NOT_VERIFIED, GoogleOidcUserService.ACCOUNT_EXISTS,
                    GoogleOidcUserService.ACCOUNT_LOCKED, GoogleOidcUserService.WRONG_GOOGLE_ACCOUNT);

    private final PinReauthCookie pinReauthCookie;

    @Value("${app.frontend-url}")
    private String frontendUrl;

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {
        String error = exception instanceof OAuth2AuthenticationException oauth
                && KNOWN_ERRORS.contains(oauth.getError().getErrorCode())
                ? oauth.getError().getErrorCode() : "oauth_failed";
        Optional<String> pinFlow = pinReauthCookie.read(request);
        if (pinFlow.isPresent()) {
            response.addHeader(HttpHeaders.SET_COOKIE, pinReauthCookie.clear());
            getRedirectStrategy().sendRedirect(request, response,
                    UriComponentsBuilder.fromUriString(frontendUrl).path("/settings/pin")
                            .queryParam("flow", pinFlow.get())
                            .queryParam("error", error).build().toUriString());
            return;
        }
        getRedirectStrategy().sendRedirect(request, response,
                UriComponentsBuilder.fromUriString(frontendUrl).path("/oauth2/callback")
                        .queryParam("error", error).build().toUriString());
    }
}
