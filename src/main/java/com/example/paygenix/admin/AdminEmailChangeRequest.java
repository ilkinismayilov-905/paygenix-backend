package com.example.paygenix.admin;

import com.example.paygenix.entity.User;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** New sign-in email and audit reason for a KYC-verified user (T-108). */
public record AdminEmailChangeRequest(
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(max = 500) String reason
) {
    public AdminEmailChangeRequest {
        email = User.normalizeEmail(email);
        reason = reason == null ? null : reason.trim();
    }

    // Never print the email or reason to logs.
    @Override
    public String toString() {
        return "AdminEmailChangeRequest[]";
    }
}
