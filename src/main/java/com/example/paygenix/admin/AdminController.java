package com.example.paygenix.admin;

import com.example.paygenix.dto.ApiResponseData;
import com.example.paygenix.entity.User;
import com.example.paygenix.enums.ReportStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN_ROLE')")
@Tag(name = "Admin: users and reports", description = "Find, lock and unlock users; work through problem reports (admins only)")
@SecurityRequirement(name = "bearerAuth")
public class AdminController {

    private final AdminService adminService;

    @Operation(summary = "Find users", description = "query matches part of the email or username (case-insensitive); newest first.")
    @GetMapping("/users")
    public ResponseEntity<ApiResponseData<AdminPage<AdminUserItem>>> users(
            @RequestParam(defaultValue = "") @Size(max = 100) String query,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return ResponseEntity.ok(ApiResponseData.success(adminService.users(query, page, size)));
    }

    @Operation(summary = "Lock a user", description = "Sign-in and every session stop at once. Not for yourself or other admins. "
            + "The reason goes to the append-only audit log.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Locked"),
            @ApiResponse(responseCode = "400", description = "Blank reason or longer than 500 characters (VALIDATION_FAILED)"),
            @ApiResponse(responseCode = "403", description = "The user is an admin (ADMIN_TARGET)"),
            @ApiResponse(responseCode = "404", description = "No such user (NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "Your own account (CANNOT_LOCK_SELF)")
    })
    @PostMapping("/users/{id}/lock")
    public ResponseEntity<ApiResponseData<AdminUserItem>> lock(@AuthenticationPrincipal User admin, @PathVariable Long id,
                                                               @Valid @RequestBody AdminLockRequest request) {
        return ResponseEntity.ok(ApiResponseData.success(adminService.setLocked(admin, id, true, request.reason())));
    }

    @Operation(summary = "Unlock a user", description = "The reason goes to the append-only audit log.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Unlocked"),
            @ApiResponse(responseCode = "400", description = "Blank reason or longer than 500 characters (VALIDATION_FAILED)"),
            @ApiResponse(responseCode = "403", description = "The user is an admin (ADMIN_TARGET)"),
            @ApiResponse(responseCode = "404", description = "No such user (NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "Your own account (CANNOT_LOCK_SELF)")
    })
    @PostMapping("/users/{id}/unlock")
    public ResponseEntity<ApiResponseData<AdminUserItem>> unlock(@AuthenticationPrincipal User admin, @PathVariable Long id,
                                                                 @Valid @RequestBody AdminLockRequest request) {
        return ResponseEntity.ok(ApiResponseData.success(adminService.setLocked(admin, id, false, request.reason())));
    }

    @Operation(summary = "Change a verified user's email", description = "For account recovery when a KYC-verified user lost access "
            + "to their previous inbox. Records an append-only audit entry, revokes all active sessions, and notifies both addresses.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Email changed, audit recorded, all sessions revoked"),
            @ApiResponse(responseCode = "400", description = "Malformed email or blank/overlong reason (VALIDATION_FAILED), or same as current email (EMAIL_UNCHANGED)"),
            @ApiResponse(responseCode = "403", description = "The user is an admin (ADMIN_TARGET)"),
            @ApiResponse(responseCode = "404", description = "No such user (NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "Your own account (CANNOT_EDIT_SELF), user's identity is not verified (KYC_REQUIRED), or email already taken (EMAIL_TAKEN)")
    })
    @PostMapping("/users/{id}/email")
    public ResponseEntity<ApiResponseData<AdminUserItem>> changeEmail(@AuthenticationPrincipal User admin,
                                                                      @PathVariable Long id,
                                                                      @Valid @RequestBody AdminEmailChangeRequest request) {
        return ResponseEntity.ok(ApiResponseData.success(adminService.changeEmail(admin, id, request.email(), request.reason())));
    }

    @Operation(summary = "Problem reports by status", description = "Newest first.")
    @GetMapping("/reports")
    public ResponseEntity<ApiResponseData<AdminPage<AdminReportItem>>> reports(
            @RequestParam(defaultValue = "OPEN") ReportStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return ResponseEntity.ok(ApiResponseData.success(adminService.reports(status, page, size)));
    }

    @Operation(summary = "Set a report's status", description = "OPEN, IN_PROGRESS, RESOLVED or REJECTED.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Updated"),
            @ApiResponse(responseCode = "404", description = "No such report (NOT_FOUND)")
    })
    @PatchMapping("/reports/{id}")
    public ResponseEntity<ApiResponseData<AdminReportItem>> setStatus(@AuthenticationPrincipal User admin, @PathVariable Long id,
                                                                      @Valid @RequestBody ReportStatusRequest request) {
        return ResponseEntity.ok(ApiResponseData.success(adminService.setReportStatus(admin, id, request.status())));
    }
}
