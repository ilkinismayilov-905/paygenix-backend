package com.example.paygenix.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChangePasswordRequest(
        @NotBlank(message = "Current password is required")
        @Size(max = 72, message = "Password must be at most 72 characters")
        @BcryptLength
        String currentPassword,
        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be 8-72 characters")
        @BcryptLength
        String newPassword
) {
    @Override
    public String toString() {
        return "ChangePasswordRequest[]";
    }
}
