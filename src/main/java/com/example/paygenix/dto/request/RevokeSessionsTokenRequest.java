package com.example.paygenix.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RevokeSessionsTokenRequest(
        @NotBlank(message = "Token is required")
        @Size(max = 512, message = "Invalid token")
        String token
) {
    @Override
    public String toString() {
        return "RevokeSessionsTokenRequest[]";
    }
}
