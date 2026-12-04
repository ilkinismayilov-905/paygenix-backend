package com.example.paygenix.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Carries the active forgot-PIN flow id across the full-page Google OAuth redirect (T-139), without keeping anything in
 * browser storage (ADR 0001). Scoped to /login/oauth2 with SameSite=Lax so Google's top-level callback delivers it and
 * no API route ever receives it. Holds only the flow UUID; actual proof is the one-time OAuthCodeService code.
 */
@Component
public class PinReauthCookie {

    public static final String NAME = "pg_pin_flow";
    private static final String PATH = "/login/oauth2";
    private static final Duration MAX_AGE = Duration.ofMinutes(2);

    private final boolean secure;

    public PinReauthCookie(@Value("${app.refresh-cookie.secure:true}") boolean secure) {
        this.secure = secure;
    }

    public String issue(String flowId) {
        return build(flowId, MAX_AGE);
    }

    public String clear() {
        return build("", Duration.ZERO);
    }

    public Optional<String> read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return Optional.empty();
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName())) {
                String val = cookie.getValue();
                if (val != null && val.matches("[0-9a-fA-F-]{1,64}")) {
                    return Optional.of(val);
                }
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private String build(String value, Duration age) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true).secure(secure).sameSite("Lax").path(PATH).maxAge(age)
                .build().toString();
    }
}
