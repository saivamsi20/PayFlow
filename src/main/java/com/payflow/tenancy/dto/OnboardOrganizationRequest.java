package com.payflow.tenancy.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** FR-1.1 request body. */
public record OnboardOrganizationRequest(
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Email String ownerEmail,
        @NotBlank @Size(min = 12, max = 128, message = "Password must be at least 12 characters")
        String password) {
}
