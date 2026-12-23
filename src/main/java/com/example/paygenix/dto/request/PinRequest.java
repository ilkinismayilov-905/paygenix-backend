package com.example.paygenix.dto.request;

import com.example.paygenix.dto.LegalDocumentRef;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

// Last onboarding step: the login password, the 6-digit transaction PIN and the Terms/Privacy versions the user accepted.
public record PinRequest(
        @NotBlank(message = "PIN is required")
        @Pattern(regexp = "\\d{6}", message = "PIN must be 6 digits")
        String pin,
        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be 8-72 characters")
        @BcryptLength
        String password,
        // may be empty only when nothing is published; the service checks that nothing stays pending
        @NotNull(message = "Accepted legal documents are required")
        @Size(max = 10)
        List<@NotNull @Valid LegalDocumentRef> acceptedLegalDocuments
) {
    @Override
    public String toString() {
        return "PinRequest[]";
    }
}
