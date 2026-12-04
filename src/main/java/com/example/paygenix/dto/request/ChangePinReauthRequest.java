package com.example.paygenix.dto.request;

import jakarta.validation.constraints.Size;

public record ChangePinReauthRequest(
        @Size(max = 72, message = "Password must be at most 72 characters")
        String password,
        @Size(max = 512, message = "Invalid verification code")
        String oauthCode
) {
    @Override
    public String toString() {
        return "ChangePinReauthRequest[]";
    }
}
