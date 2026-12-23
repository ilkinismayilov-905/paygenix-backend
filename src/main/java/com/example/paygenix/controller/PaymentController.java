package com.example.paygenix.controller;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import com.example.paygenix.admin.AdminPage;
import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.dto.request.ConfirmPaymentRequest;
import com.example.paygenix.dto.request.PaymentRequest;
import com.example.paygenix.dto.response.PaymentResponse;
import com.example.paygenix.dto.response.PaymentTransactionResponse;
import com.example.paygenix.entity.User;
import com.example.paygenix.service.IdempotencyService;
import com.example.paygenix.service.PaymentService;
import com.example.paygenix.service.PaymentTransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping("/api/v1/payment")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Payment Management", description = "APIs for initiating, confirming, and viewing payment transactions")
@SecurityRequirement(name = "bearerAuth")
public class PaymentController {

    private final PaymentService paymentService;
    private final IdempotencyService idempotencyService;
    private final PaymentTransactionService ptService;

    @Operation(
            summary = "Initiate payment transfer",
            description = "Starts a payment flow between cards. Returns a Flow ID required for confirmation."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Payment flow initiated successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid payment request (non-positive amount, malformed card number), or Idempotency-Key header blank or over 255 characters (INVALID_IDEMPOTENCY_KEY)"),
            @ApiResponse(responseCode = "403", description = "Current Terms/Privacy not accepted (LEGAL_ACCEPTANCE_REQUIRED)"),
            @ApiResponse(responseCode = "404", description = "Card not found or not owned by the caller"),
            @ApiResponse(responseCode = "409", description = "Insufficient balance, or card busy (retry with the same Idempotency-Key)"),
            @ApiResponse(responseCode = "422", description = "Idempotency-Key already used for a different request"),
            @ApiResponse(responseCode = "401", description = "Unauthorized access")
    })
    @PostMapping("/initiate")
    public ResponseEntity<ApiResponseData<String>> initiatePayment(
            @Valid @RequestBody PaymentRequest request,
            @AuthenticationPrincipal User user,
            @Parameter(description = "Client-generated unique key (e.g. UUID); a retry with the same key returns the first result")
            @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        log.info("Initiating payment for user: {}", user.getId());

        String flowId = idempotencyService.execute(user, idempotencyKey,
                "payment-initiate|" + request.phoneNumber() + "|" + request.fromCardId()
                        + "|" + request.amount().stripTrailingZeros().toPlainString(),
                String.class, () -> paymentService.transfer(request, user));
        return ResponseEntity.ok(ApiResponseData.success(flowId));
    }

    @Operation(
            summary = "Confirm payment",
            description = "Finalizes the payment using the Flow ID and user's secure PIN."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Payment confirmed and processed successfully"),
            @ApiResponse(responseCode = "400", description = "Validation failed (flow ID missing, PIN not 6 digits), or Idempotency-Key header blank or over 255 characters (INVALID_IDEMPOTENCY_KEY)"),
            @ApiResponse(responseCode = "403", description = "Wrong PIN (INVALID_PIN), or current Terms/Privacy not accepted (LEGAL_ACCEPTANCE_REQUIRED)"),
            @ApiResponse(responseCode = "404", description = "Payment flow not found or not owned by the caller"),
            @ApiResponse(responseCode = "429", description = "Too many wrong PINs; PIN checks locked for 15 minutes (PIN_LOCKED); see Retry-After"),
            @ApiResponse(responseCode = "409", description = "Payment already processed (PAYMENT_ALREADY_PROCESSED), insufficient balance, "
                    + "busy or a confirm with this Idempotency-Key still running (RESOURCE_BUSY; retry with the same key), "
                    + "or the operator delivered after the amount was returned (PAYMENT_NEEDS_REVIEW)"),
            @ApiResponse(responseCode = "410", description = "Not confirmed within 15 minutes of starting (PAYMENT_EXPIRED); start again"),
            @ApiResponse(responseCode = "422", description = "Idempotency-Key already used for a different request, or the operator refused the number (PHONE_TOPUP_REJECTED; nothing charged)"),
            @ApiResponse(responseCode = "504", description = "The operator did not answer (PROVIDER_TIMEOUT): the amount is held, not paid. "
                    + "Confirm again (same Idempotency-Key) to retry with the same operator reference; otherwise it is settled "
                    + "or returned automatically once the operator's record is known")
    })
    @PostMapping("/confirm")
    public ResponseEntity<ApiResponseData<PaymentResponse>> confirmPayment(
            @Valid @RequestBody ConfirmPaymentRequest request,
            @AuthenticationPrincipal User user,
            @Parameter(description = "Client-generated unique key (e.g. UUID); a retry with the same key returns the first result")
            @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        log.info("Confirming payment flow: {} for user: {}", request.flowId(), user.getId());

        // in steps (T-144): the amount is held and committed before the operator is called, outside any transaction
        PaymentResponse response = idempotencyService.executeInSteps(user, idempotencyKey,
                "payment-confirm|" + request.flowId(),
                PaymentResponse.class, () -> paymentService.confirmPayment(request.flowId(), request.pin(), user));

        return ResponseEntity.ok(ApiResponseData.success(response));
    }

    @Operation(
            summary = "Get transaction history",
            description = "Payment transactions of all users (admin only). Newest first, in pages."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Transaction history retrieved successfully")
    })
    @PreAuthorize("hasRole('ADMIN_ROLE')")
    @GetMapping("/history")
    public ResponseEntity<ApiResponseData<AdminPage<PaymentTransactionResponse>>> getPaymentHistory(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        log.info("Fetching payment transaction history");
        AdminPage<PaymentTransactionResponse> list = ptService.getHistory(page, size);
        return ResponseEntity.ok(ApiResponseData.success(list));
    }
}