package com.example.paygenix.controller;

import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.dto.request.ChangePinReauthRequest;
import com.example.paygenix.dto.request.ChangePinRequest;
import com.example.paygenix.dto.request.DirectChangePinRequest;
import com.example.paygenix.dto.request.OtpRequest;
import com.example.paygenix.dto.response.ChangePinStartResponse;
import com.example.paygenix.dto.response.SuccessResponse;
import com.example.paygenix.entity.User;
import com.example.paygenix.security.PinReauthCookie;
import com.example.paygenix.service.OnboardingChangePinService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/change-pin")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "PIN Management", description = "Change PIN with the current PIN, or recover a forgotten PIN with email OTP and re-authentication")
@SecurityRequirement(name = "bearerAuth")
public class ChangePinController {

    private final OnboardingChangePinService service;
    private final PinReauthCookie pinReauthCookie;

    @Operation(
            summary = "Change PIN with the current PIN",
            description = "Updates the transaction PIN after checking the current one (shares the 5-attempt PIN lockout with payments). "
                    + "Sends a PIN-changed security email with a one-time sign-out-everywhere link."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "PIN updated"),
            @ApiResponse(responseCode = "400", description = "PIN not 6 digits (VALIDATION_FAILED), mismatch (PIN_MISMATCH), or same as current (PIN_UNCHANGED)"),
            @ApiResponse(responseCode = "403", description = "Wrong current PIN (INVALID_PIN) or no PIN set yet (PIN_NOT_SET)"),
            @ApiResponse(responseCode = "429", description = "Too many wrong PINs (PIN_LOCKED), with Retry-After")
    })
    @PutMapping
    public ResponseEntity<SuccessResponse<Void>> changeWithCurrentPin(
            @AuthenticationPrincipal User user,
            @Valid @RequestBody DirectChangePinRequest request
    ) {
        service.changeWithCurrentPin(user.getId(), request.currentPin(), request.newPin(), request.reEnterNewPin());
        return ResponseEntity.ok(SuccessResponse.empty());
    }

    @Operation(
            summary = "Start forgot-PIN recovery",
            description = "Sends an OTP to the authenticated user's email and returns the flow ID and which second factor "
                    + "(PASSWORD or GOOGLE) is required after the code. Completing recovery also clears a PIN lockout."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "OTP sent and recovery flow started"),
            @ApiResponse(responseCode = "403", description = "No PIN set yet (PIN_NOT_SET); use POST /api/v1/user/pin. "
                    + "Or the password was reset in the last 24 hours (PIN_RECOVERY_ON_HOLD), with Retry-After"),
            @ApiResponse(responseCode = "429", description = "Code requested within the last minute (OTP_SEND_TOO_FREQUENT), with Retry-After")
    })
    @PostMapping
    public ResponseEntity<ApiResponseData<ChangePinStartResponse>> initiatePinChange(@AuthenticationPrincipal User user) {
        log.info("Initiating forgot-PIN flow for user {}", user.getId());
        return ResponseEntity.ok(ApiResponseData.success(service.startRecovery(user.getId())));
    }

    @Operation(
            summary = "Verify recovery OTP",
            description = "Verifies the 6-digit code sent to the user's email; the flow then requires password or Google re-authentication."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "OTP verified successfully"),
            @ApiResponse(responseCode = "400", description = "Wrong code (INVALID_OTP) or expired code (OTP_EXPIRED)"),
            @ApiResponse(responseCode = "404", description = "No such flow for this user (NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "Code already verified (INVALID_STEP)"),
            @ApiResponse(responseCode = "410", description = "Flow expired (FLOW_EXPIRED)"),
            @ApiResponse(responseCode = "429", description = "Too many wrong codes (TOO_MANY_ATTEMPTS)")
    })
    @PostMapping("/{flowId}/otp")
    public ResponseEntity<SuccessResponse<Void>> verifyOtp(
            @Parameter(description = "Unique identifier for the PIN recovery process")
            @PathVariable String flowId,
            @Valid @RequestBody OtpRequest request,
            @AuthenticationPrincipal User user
    ) {
        log.info("Verifying OTP for flow ID: {}", flowId);
        service.verifyOtp(flowId, user.getEmail(), request.otp());
        return ResponseEntity.ok(SuccessResponse.empty());
    }

    @Operation(
            summary = "Prepare Google re-authentication for forgot-PIN",
            description = "Sets a short-lived HttpOnly cookie naming this flow before the browser navigates to "
                    + "/oauth2/authorization/google, so the OAuth callback returns to /settings/pin with a one-time proof."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Ready to navigate to /oauth2/authorization/google"),
            @ApiResponse(responseCode = "404", description = "No such flow for this user (NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "Not a Google account or wrong step (INVALID_STEP)"),
            @ApiResponse(responseCode = "410", description = "Flow expired (FLOW_EXPIRED)")
    })
    @PostMapping("/{flowId}/reauth/google")
    public ResponseEntity<SuccessResponse<Void>> prepareGoogleReauth(
            @PathVariable String flowId,
            @AuthenticationPrincipal User user
    ) {
        service.requireGoogleReauthReady(flowId, user.getId());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, pinReauthCookie.issue(flowId))
                .body(SuccessResponse.empty());
    }

    @Operation(
            summary = "Re-authenticate for forgot-PIN",
            description = "Checks the account password (for password accounts) or the one-time Google re-auth code (for Google accounts) "
                    + "after the email OTP was verified."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Identity re-verified; ready to set a new PIN"),
            @ApiResponse(responseCode = "400", description = "Missing or malformed credential (VALIDATION_FAILED)"),
            @ApiResponse(responseCode = "403", description = "Wrong password (INVALID_PASSWORD) or invalid/expired Google proof (INVALID_REAUTH), "
                    + "or the password was reset in the last 24 hours (PIN_RECOVERY_ON_HOLD), with Retry-After"),
            @ApiResponse(responseCode = "404", description = "No such flow for this user (NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "OTP not verified yet or already re-authenticated (INVALID_STEP)"),
            @ApiResponse(responseCode = "410", description = "Flow expired (FLOW_EXPIRED)"),
            @ApiResponse(responseCode = "429", description = "Too many password attempts (LOGIN_LOCKED or LOGIN_RATE_LIMITED), with Retry-After")
    })
    @PostMapping("/{flowId}/reauth")
    public ResponseEntity<SuccessResponse<Void>> reauthenticate(
            @PathVariable String flowId,
            @AuthenticationPrincipal User user,
            @Valid @RequestBody ChangePinReauthRequest request,
            HttpServletRequest httpRequest
    ) {
        service.reauthenticate(flowId, user.getId(), request, httpRequest.getRemoteAddr());
        return ResponseEntity.ok(SuccessResponse.empty());
    }

    @Operation(
            summary = "Complete forgot-PIN recovery",
            description = "Sets the new PIN after both the email OTP and password/Google re-authentication succeeded, "
                    + "clears any PIN lockout, and sends a PIN-changed email with a sign-out-everywhere link."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "PIN updated and any PIN lockout cleared"),
            @ApiResponse(responseCode = "400", description = "PINs do not match (PIN_MISMATCH), same as current (PIN_UNCHANGED), or invalid format (VALIDATION_FAILED)"),
            @ApiResponse(responseCode = "404", description = "No such flow for this user (NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "OTP or re-authentication not completed yet (INVALID_STEP)"),
            @ApiResponse(responseCode = "410", description = "Flow expired (FLOW_EXPIRED)")
    })
    @PostMapping("/{flowId}/pin")
    public ResponseEntity<SuccessResponse<Void>> changePin(
            @Parameter(description = "Unique identifier for the PIN recovery process")
            @PathVariable String flowId,
            @Valid @RequestBody ChangePinRequest request,
            @AuthenticationPrincipal User user
    ) {
        log.info("Updating PIN for flow ID: {}", flowId);
        service.changePin(flowId, user.getEmail(), request.newPin(), request.reEnterNewPin());
        return ResponseEntity.ok(SuccessResponse.empty());
    }
}
