package com.example.paygenix.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Why an admin locks or unlocks an account; kept in the audit log (T-159). */
public record AdminLockRequest(@NotBlank @Size(max = 500) String reason) {

    public AdminLockRequest {
        reason = reason == null ? null : reason.trim();
    }

    // Never print the reason to logs.
    @Override
    public String toString() {
        return "AdminLockRequest[]";
    }
}
