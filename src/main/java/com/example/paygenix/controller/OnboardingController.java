package com.example.paygenix.controller;

import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.dto.request.*;
import com.example.paygenix.service.OnboardingService;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/onboarding")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Onboarding", description = "APIs for user registration and onboarding workflow")
public class OnboardingController {

    private final OnboardingService service;

    @Operation(summary = "Submit email", description = "Starts the onboarding process by submitting an email and initiating a flow.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Email submitted, flow ID generated"),
            @ApiResponse(responseCode = "400", description = "Invalid email format"),
            @ApiResponse(responseCode = "429", description = "A code was sent to this email in the last minute (OTP_SEND_TOO_FREQUENT), "
                    + "or more than 5 a day to one email or 20 an hour from one address (SIGN_UP_MAIL_LIMIT), with Retry-After")
    })
    @PostMapping("/email")
    public ResponseEntity<ApiResponseData<String>> submitEmail(@Valid @RequestBody EmailRequest request, HttpServletRequest httpRequest) {
        log.info("Starting onboarding");
        String flowId = service.submitEmail(request.email(), httpRequest.getRemoteAddr());
        return ResponseEntity.ok(ApiResponseData.success(flowId));
    }

    @Operation(summary = "Verify OTP", description = "Verifies the One-Time Password sent to the user's email.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "OTP verified successfully"),
            @ApiResponse(responseCode = "400", description = "Wrong code (INVALID_OTP) or expired code (OTP_EXPIRED)"),
            @ApiResponse(responseCode = "404", description = "No such flow (FLOW_NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "Code already verified (INVALID_STEP)"),
            @ApiResponse(responseCode = "410", description = "Flow expired (FLOW_EXPIRED)"),
            @ApiResponse(responseCode = "429", description = "Too many wrong codes (TOO_MANY_ATTEMPTS)")
    })
    @PostMapping("/{flowId}/otp")
    public ResponseEntity<ApiResponseData<String>> verifyOtp(
            @Parameter(description = "The unique flow ID") @PathVariable String flowId,
            @Valid @RequestBody OtpRequest request) {
        log.info("Verifying OTP for flow ID: {}", flowId);
        String result = service.verifyOtp(flowId, request.otp());
        return ResponseEntity.ok(ApiResponseData.success(result));
    }

    @Operation(summary = "Set full name", description = "Updates the user's full name in the onboarding flow.")
    @SecurityRequirement(name = "bearerAuth")
    @PreAuthorize("hasAuthority('onboarding')")
    @PutMapping("/{flowId}/full-name")
    public ResponseEntity<ApiResponseData<Void>> setFullName(
            @PathVariable String flowId,
            @Valid @RequestBody FullNameRequest request) {
        log.info("Setting full name for flow ID: {}", flowId);
        service.setFullName(flowId, request.fullName());
        return ResponseEntity.ok(ApiResponseData.success(null));
    }

    @Operation(summary = "Set username", description = "Assigns a unique username to the user during onboarding.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Username set"),
            @ApiResponse(responseCode = "409", description = "Username taken (USERNAME_TAKEN) or flow not at this step (INVALID_STEP)"),
            @ApiResponse(responseCode = "429", description = "More than 10 checks per flow or 30 per IP in 15 minutes (USERNAME_CHECK_LIMIT), with Retry-After")
    })
    @SecurityRequirement(name = "bearerAuth")
    @PreAuthorize("hasAuthority('onboarding')")
    @PutMapping("/{flowId}/username")
    public ResponseEntity<ApiResponseData<Void>> setUsername(
            @PathVariable String flowId,
            @Valid @RequestBody UsernameRequest request,
            HttpServletRequest httpRequest) {
        log.info("Setting username for flow ID: {}", flowId);
        service.setUsername(flowId, request.username(), httpRequest.getRemoteAddr());
        return ResponseEntity.ok(ApiResponseData.success(null));
    }

    @Operation(summary = "Set PIN and complete onboarding", description = "Finalizes the onboarding with the login password, the 6-digit transaction PIN and acceptedLegalDocuments: the Terms and Privacy versions shown to the user (from GET /api/v1/legal/terms and /api/v1/legal/privacy). The user then signs in through /api/v1/auth/login with email and password.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "User created; sign in through /api/v1/auth/login"),
            @ApiResponse(responseCode = "400", description = "PIN not 6 digits, password not 8-72 characters / over 72 UTF-8 bytes, or malformed acceptedLegalDocuments (VALIDATION_FAILED)"),
            @ApiResponse(responseCode = "404", description = "No such flow (FLOW_NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "Flow not at this step (INVALID_STEP), or email/username taken by another sign-up meanwhile (ALREADY_TAKEN), or acceptedLegalDocuments are not the active Terms/Privacy versions (LEGAL_VERSION_OUTDATED; nothing was saved, reload the texts and retry)"),
            @ApiResponse(responseCode = "410", description = "Flow expired (FLOW_EXPIRED)")
    })
    @SecurityRequirement(name = "bearerAuth")
    @PreAuthorize("hasAuthority('onboarding')")
    @PutMapping("/{flowId}/pin")
    public ResponseEntity<ApiResponseData<Void>> setPin(
            @PathVariable String flowId,
            @Valid @RequestBody PinRequest request) {
        log.info("Setting PIN and finalizing onboarding for flow ID: {}", flowId);
        service.setPin(flowId, request.pin(), request.password(), request.acceptedLegalDocuments());
        return ResponseEntity.ok(ApiResponseData.success(null));
    }
}