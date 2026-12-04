package com.example.paygenix.dto.response;

public record ChangePinStartResponse(
        String flowId,
        Reauth reauth
) {
    public enum Reauth {
        PASSWORD,
        GOOGLE
    }
}
