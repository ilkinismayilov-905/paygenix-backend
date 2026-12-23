package com.example.paygenix.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record PasswordResetRequest(
        @NotBlank
        @Pattern(regexp = "\\d{6}", message = "Code must be 6 digits")
        String otp,
        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be 8-72 characters")
        @BcryptLength
        String newPassword
) {
    @Override
    public String toString() {
        return "PasswordResetRequest[]";
    }
}
