package com.example.paygenix.controller;

import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.dto.request.RevokeSessionsTokenRequest;
import com.example.paygenix.dto.response.SessionResponse;
import com.example.paygenix.entity.User;
import com.example.paygenix.security.RefreshCookie;
import com.example.paygenix.service.SessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/sessions")
@RequiredArgsConstructor
@Tag(name = "Sessions", description = "Signed-in devices of the current user")
@SecurityRequirement(name = "bearerAuth")
public class SessionController {

    private final SessionService sessionService;
    private final RefreshCookie refreshCookie;

    @Operation(summary = "List active sessions", description = "One entry per signed-in device; `current` marks the one making this request.")
    @GetMapping
    public ResponseEntity<ApiResponseData<List<SessionResponse>>> list(
            @AuthenticationPrincipal User user,
            @RequestAttribute(SessionService.SESSION_ID_ATTRIBUTE) UUID currentSessionId) {
        return ResponseEntity.ok(ApiResponseData.success(sessionService.list(user.getId(), currentSessionId)));
    }

    @Operation(summary = "Revoke one session", description = "Signs that device out: its refresh and access tokens stop working at once. Revoking the current session is a logout.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Session revoked"),
            @ApiResponse(responseCode = "404", description = "No active session with this id for this user")
    })
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponseData<Void>> revoke(
            @AuthenticationPrincipal User user,
            @PathVariable UUID id,
            @RequestAttribute(SessionService.SESSION_ID_ATTRIBUTE) UUID currentSessionId) {
        sessionService.revoke(user.getId(), id);
        var ok = ResponseEntity.ok();
        // Signing this device out also drops its refresh cookie; revoking another device leaves it alone.
        if (id.equals(currentSessionId)) ok.header(HttpHeaders.SET_COOKIE, refreshCookie.clear());
        return ok.body(ApiResponseData.success(null));
    }

    @Operation(summary = "Revoke all sessions", description = "Signs out every device, including this one.")
    @DeleteMapping
    public ResponseEntity<ApiResponseData<Void>> revokeAll(@AuthenticationPrincipal User user) {
        sessionService.revokeAll(user.getId());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, refreshCookie.clear()).body(ApiResponseData.success(null));
    }

    @Operation(summary = "Revoke all sessions with an alert-email token",
            description = "Redeems the one-time token from a security alert email (such as the PIN-changed notice) "
                    + "to sign out every device without signing in.")
    @SecurityRequirements
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "All sessions revoked"),
            @ApiResponse(responseCode = "400", description = "Token invalid, expired or already used (INVALID_SIGN_OUT_TOKEN) or malformed (VALIDATION_FAILED)")
    })
    @PostMapping("/revoke-by-token")
    public ResponseEntity<ApiResponseData<Void>> revokeAllByToken(@Valid @RequestBody RevokeSessionsTokenRequest request) {
        sessionService.revokeAllByToken(request.token());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, refreshCookie.clear()).body(ApiResponseData.success(null));
    }
}
