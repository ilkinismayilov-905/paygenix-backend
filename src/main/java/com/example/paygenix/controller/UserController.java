package com.example.paygenix.controller;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import com.example.paygenix.admin.AdminPage;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import com.example.paygenix.service.SessionService;
import com.example.paygenix.service.PasswordService;
import com.example.paygenix.dto.request.ChangePasswordRequest;
import com.example.paygenix.dto.request.SetPinRequest;
import com.example.paygenix.entity.User;
import jakarta.validation.Valid;
import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.dto.response.UserResponse;
import com.example.paygenix.service.OnboardingChangePinService;
import com.example.paygenix.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;


@RestController
@RequestMapping("/api/v1/user")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "User Management", description = "APIs for user data retrieval and generic media file handling")
@SecurityRequirement(name = "bearerAuth")
public class UserController {

    private final UserService userService;
    private final OnboardingChangePinService changePinService;
    private final PasswordService passwordService;

    @Operation(
            summary = "Get all users",
            description = "All registered users (admin only). Newest first, in pages."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "User list retrieved successfully"),
            @ApiResponse(responseCode = "401", description = "Unauthorized access")
    })
    @PreAuthorize("hasRole('ADMIN_ROLE')")
    @GetMapping
    public ResponseEntity<ApiResponseData<AdminPage<UserResponse>>> getAllUsers(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        log.info("Fetching all users from the system");
        AdminPage<UserResponse> list = userService.getAll(page, size);
        return ResponseEntity.ok(ApiResponseData.success(list));
    }

    @Operation(summary = "Set the first transaction PIN",
            description = "For Google accounts, which are created without a PIN. Payments and transfers answer 403 PIN_NOT_SET until it is set. "
                    + "Mails the owner a link that signs out every device.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "PIN set"),
            @ApiResponse(responseCode = "400", description = "PIN is not 6 digits"),
            @ApiResponse(responseCode = "409", description = "PIN already set (PIN_ALREADY_SET); use the change-PIN flow")
    })
    @PostMapping("/pin")
    public ResponseEntity<ApiResponseData<Void>> setFirstPin(@AuthenticationPrincipal User user,
                                                             @Valid @RequestBody SetPinRequest request) {
        changePinService.setFirstPin(user.getId(), request.pin());
        return ResponseEntity.ok(ApiResponseData.success(null));
    }

    @Operation(summary = "Change the login password", description = "Needs the current password (counted with the login attempts). "
            + "Signs out every other device and mails the owner.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Password changed"),
            @ApiResponse(responseCode = "400", description = "Same as the current one (PASSWORD_UNCHANGED) or outside the rules (VALIDATION_FAILED)"),
            @ApiResponse(responseCode = "403", description = "Wrong current password (INVALID_PASSWORD)"),
            @ApiResponse(responseCode = "409", description = "Google account without a password (PASSWORD_NOT_SET)"),
            @ApiResponse(responseCode = "429", description = "Too many attempts (LOGIN_LOCKED or LOGIN_RATE_LIMITED), with Retry-After")
    })
    @PutMapping("/password")
    public ResponseEntity<ApiResponseData<Void>> changePassword(@AuthenticationPrincipal User user,
                                                                @RequestAttribute(SessionService.SESSION_ID_ATTRIBUTE) UUID currentSessionId,
                                                                @Valid @RequestBody ChangePasswordRequest request,
                                                                HttpServletRequest httpRequest) {
        passwordService.change(user.getId(), currentSessionId, request.currentPassword(), request.newPassword(),
                httpRequest.getRemoteAddr());
        return ResponseEntity.ok(ApiResponseData.success(null));
    }
}
