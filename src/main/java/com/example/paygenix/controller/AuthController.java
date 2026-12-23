package com.example.paygenix.controller;

import org.springframework.web.bind.annotation.PathVariable;
import com.example.paygenix.service.PasswordService;
import com.example.paygenix.dto.request.PasswordResetRequest;
import com.example.paygenix.dto.request.EmailRequest;
import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.dto.request.LoginRequest;
import com.example.paygenix.dto.request.OAuthExchangeRequest;
import com.example.paygenix.dto.response.JwtTokenResponse;
import com.example.paygenix.dto.response.UserMeResponse;
import com.example.paygenix.entity.User;
import com.example.paygenix.exceptions.InvalidRefreshTokenException;
import com.example.paygenix.exceptions.UserNotLoginException;
import com.example.paygenix.security.RefreshCookie;
import com.example.paygenix.service.AuthService;
import com.example.paygenix.service.LegalAcceptanceService;
import com.example.paygenix.service.SessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Authentication", description = "İstifadəçi girişi, token yenilənməsi və profil məlumatları üçün API-lar")
public class AuthController {

    private final AuthService authService;
    private final SessionService sessionService;
    private final ClientRegistrationRepository clientRegistrationRepository;
    private final RefreshCookie refreshCookie;
    private final LegalAcceptanceService legalAcceptanceService;
    private final PasswordService passwordService;

    @Operation(summary = "Sistem salamlaması", description = "Servisin aktiv olub-olmadığını yoxlamaq üçün sadə endpoint.")
    @GetMapping("/")
    public String loginWeb() {
        return "Welcome to Paygenix!";
    }

    @Operation(summary = "Giriş (Login)", description = "İstifadəçi adı və şifrə ilə sistemə daxil olaraq JWT token əldə edir.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Giriş uğurludur"),
            @ApiResponse(responseCode = "401", description = "Yanlış məlumatlar", content = @Content),
            @ApiResponse(responseCode = "403", description = "Account is locked (ACCOUNT_LOCKED)", content = @Content),
            @ApiResponse(responseCode = "429", description = "More than 5 attempts for this email in 15 minutes (LOGIN_LOCKED), "
                    + "or more than 30 from this client address (LOGIN_RATE_LIMITED); see Retry-After", content = @Content)
    })
    @PostMapping("/login")
    public ResponseEntity<ApiResponseData<JwtTokenResponse>> login(
            @Valid @RequestBody LoginRequest request,
            @RequestHeader(value = HttpHeaders.USER_AGENT, required = false) String userAgent,
            HttpServletRequest httpRequest) {
        log.info("Login request received");
        JwtTokenResponse response = authService.login(request, userAgent, httpRequest.getRemoteAddr());
        return withCookie(response, "Login successful");
    }

    @Operation(
            summary = "Cari istifadəçi məlumatları",
            description = "Token-ə əsasən sistemə daxil olmuş istifadəçinin profil məlumatlarını qaytarır.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @GetMapping("/me")
    public ResponseEntity<ApiResponseData<UserMeResponse>> me(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof User user) {
            UserMeResponse responseData = new UserMeResponse(
                    user.getId(),
                    user.getPublicUsername(),
                    user.getRoles(),
                    user.getExpiresIn(),
                    legalAcceptanceService.pending(user.getId())
            );
            return ResponseEntity.ok(ApiResponseData.build(HttpStatus.OK, "User profile retrieved successfully", responseData));
        }
        throw new UserNotLoginException("User session is invalid or not found");
    }

    @Operation(summary = "Token yeniləmə (Refresh)", description = "Reads the refresh token from the " + RefreshCookie.NAME
            + " cookie and rotates it: the old one stops working. Presenting an already rotated refresh token revokes the whole "
            + "session. The request must carry an allowed Origin header.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "New access token; the rotated refresh token is set as the cookie"),
            @ApiResponse(responseCode = "401", description = "Missing, invalid, expired or revoked (INVALID_REFRESH_TOKEN), reused (REFRESH_TOKEN_REUSED), "
                    + "or from an origin that is not allowed (REFRESH_ORIGIN_REJECTED)", content = @Content)
    })
    @PostMapping("/refresh-token")
    public ResponseEntity<ApiResponseData<JwtTokenResponse>> refreshToken(
            @CookieValue(name = RefreshCookie.NAME, required = false) String cookieToken,
            @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
            HttpServletResponse servletResponse) {
        log.info("Refresh token request received");
        // The browser attaches the cookie on its own, so this needs the CSRF check.
        refreshCookie.checkOrigin(origin);
        if (cookieToken == null || cookieToken.isBlank()) throw InvalidRefreshTokenException.invalid();
        try {
            return withCookie(sessionService.refresh(cookieToken), "Token refreshed successfully");
        } catch (InvalidRefreshTokenException dead) {
            // The cookie can never work again; drop it so the browser stops sending it.
            servletResponse.addHeader(HttpHeaders.SET_COOKIE, refreshCookie.clear());
            throw dead;
        }
    }

    @Operation(summary = "Sign out this browser", description = "Revokes the session of the " + RefreshCookie.NAME
            + " cookie and clears the cookie. Needs no access token and always succeeds, even without a valid cookie, "
            + "but like a cookie refresh it must carry an allowed Origin header.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Signed out; the cookie is cleared"),
            @ApiResponse(responseCode = "401", description = "Origin not allowed (REFRESH_ORIGIN_REJECTED)", content = @Content)
    })
    @PostMapping("/logout")
    public ResponseEntity<ApiResponseData<Void>> logout(
            @CookieValue(name = RefreshCookie.NAME, required = false) String cookieToken,
            @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin) {
        // CSRF check as on refresh: the browser attaches the cookie on its own.
        refreshCookie.checkOrigin(origin);
        if (cookieToken != null && !cookieToken.isBlank()) sessionService.logout(cookieToken);
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, refreshCookie.clear()).body(ApiResponseData.success(null));
    }

    @Operation(summary = "Forgot password: send a code", description = "Returns a flow ID for the next step. The answer is the same "
            + "whether or not the email has an account; a Google account is mailed a reminder to sign in with Google instead of a code.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Accepted; a code is mailed if the email has a password account"),
            @ApiResponse(responseCode = "400", description = "Invalid email format (VALIDATION_FAILED)", content = @Content),
            @ApiResponse(responseCode = "429", description = "Asked for this email in the last minute (OTP_SEND_TOO_FREQUENT), more than 5 a day "
                    + "for one email or 20 an hour from one address (PASSWORD_RESET_LIMIT); see Retry-After", content = @Content)
    })
    @PostMapping("/password-reset")
    public ResponseEntity<ApiResponseData<String>> startPasswordReset(@Valid @RequestBody EmailRequest request,
                                                                      HttpServletRequest httpRequest) {
        return ResponseEntity.ok(ApiResponseData.success(
                passwordService.startReset(request.email(), httpRequest.getRemoteAddr())));
    }

    @Operation(summary = "Forgot password: set a new one", description = "Checks the emailed code (10 minutes, 5 tries) and sets the password. "
            + "Signs out every device and closes forgot-PIN recovery for 24 hours.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Password set; sign in with it"),
            @ApiResponse(responseCode = "400", description = "Wrong code (INVALID_OTP), expired, used or replaced code (OTP_EXPIRED), "
                    + "or a password outside the rules (VALIDATION_FAILED)", content = @Content),
            @ApiResponse(responseCode = "429", description = "Too many wrong codes (TOO_MANY_ATTEMPTS)", content = @Content)
    })
    @PostMapping("/password-reset/{flowId}")
    public ResponseEntity<ApiResponseData<Void>> resetPassword(@PathVariable String flowId,
                                                               @Valid @RequestBody PasswordResetRequest request) {
        passwordService.reset(flowId, request.otp(), request.newPassword());
        return ResponseEntity.ok(ApiResponseData.success(null));
    }

    @Operation(summary = "Google sign-in: exchange code", description = "After Google sign-in the browser lands on "
            + "FRONTEND_URL/oauth2/callback?code=... The frontend trades the code here, once, within 60 seconds, for the same tokens as /login. "
            + "On failure it lands on ?error=email_not_verified | account_exists | account_locked | oauth_failed instead.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Signed in; a new device session was started"),
            @ApiResponse(responseCode = "401", description = "Code invalid, expired or already used (INVALID_OAUTH_CODE)", content = @Content),
            @ApiResponse(responseCode = "403", description = "Account is locked (ACCOUNT_LOCKED)", content = @Content)
    })
    @PostMapping("/oauth/exchange")
    public ResponseEntity<ApiResponseData<JwtTokenResponse>> exchangeOAuthCode(
            @Valid @RequestBody OAuthExchangeRequest request,
            @RequestHeader(value = HttpHeaders.USER_AGENT, required = false) String userAgent) {
        JwtTokenResponse response = authService.loginWithOAuthCode(request.code(), userAgent);
        return withCookie(response, "Login successful");
    }

    private ResponseEntity<ApiResponseData<JwtTokenResponse>> withCookie(JwtTokenResponse tokens, String message) {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshCookie.issue(tokens.refreshToken()))
                .body(ApiResponseData.build(HttpStatus.OK, message, tokens));
    }

    @Operation(summary = "OAuth2 Provayderləri", description = "Sistemdə aktiv olan xarici giriş provayderlərinin (Google) siyahısını qaytarır.")
    @GetMapping("/providers")
    public ResponseEntity<ApiResponseData<List<String>>> getOAuth2Providers() {
        List<String> providers = new ArrayList<>();
        if (clientRegistrationRepository instanceof Iterable) {
            for (ClientRegistration registration : (Iterable<ClientRegistration>) clientRegistrationRepository) {
                providers.add(registration.getRegistrationId());
            }
        }
        return ResponseEntity.ok(ApiResponseData.build(HttpStatus.OK, "OAuth2 providers retrieved successfully", providers));
    }
}