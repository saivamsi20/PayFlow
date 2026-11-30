package com.payflow.tenancy.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.OnboardingService;
import com.payflow.tenancy.Role;
import com.payflow.tenancy.UserAccount;
import com.payflow.tenancy.UserRepository;
import com.payflow.tenancy.dto.OnboardOrganizationRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/** Organization onboarding, sub-vendors and user management (FR-1.1–FR-1.4). */
@RestController
@RequestMapping("/v1/organizations")
public class OrganizationController {

    private final OnboardingService onboarding;
    private final UserRepository users;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

    public OrganizationController(OnboardingService onboarding, UserRepository users) {
        this.onboarding = onboarding;
        this.users = users;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> onboard(@Valid @RequestBody OnboardOrganizationRequest req) {
        var created = onboarding.onboard(req.name(), req.ownerEmail(), req.password(), null);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", created.organizationId().toString(),
                "name", created.name(),
                "ownerEmail", created.ownerEmail()));
    }

    /** FR-1.4: creates a child organization with its own admin and wallets. */
    @PostMapping("/{id}/sub-vendors")
    @PreAuthorize("hasRole('MERCHANT_ADMIN')")
    public ResponseEntity<Map<String, Object>> createSubVendor(@PathVariable UUID id,
                                                               @Valid @RequestBody OnboardOrganizationRequest req) {
        UUID callerOrg = CurrentUser.organizationId();
        if (!callerOrg.equals(id)) {
            // Cross-tenant: indistinguishable from a missing organization (FR-1.10).
            throw ApiProblemException.notFound();
        }
        var created = onboarding.onboard(req.name(), req.ownerEmail(), req.password(), id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", created.organizationId().toString(),
                "name", created.name(),
                "ownerEmail", created.ownerEmail(),
                "parentOrganizationId", id.toString()));
    }

    /** FR-1.3: MERCHANT_ADMIN creates users in their organization. */
    @PostMapping("/{id}/users")
    @PreAuthorize("hasRole('MERCHANT_ADMIN')")
    public ResponseEntity<Map<String, Object>> createUser(@PathVariable UUID id,
                                                          @Valid @RequestBody CreateUserRequest req) {
        UUID callerOrg = CurrentUser.organizationId();
        if (!callerOrg.equals(id)) {
            throw ApiProblemException.notFound();
        }
        Role role;
        try {
            role = Role.valueOf(req.role());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED, "Unknown role");
        }
        if (role == Role.PLATFORM_ADMIN) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "No API creates a PLATFORM_ADMIN");
        }
        if (users.findByEmailIgnoreCase(req.email()).isPresent()) {
            throw new ApiProblemException(ErrorCode.EMAIL_ALREADY_REGISTERED,
                    "Email is already registered");
        }
        UserAccount user = users.save(new UserAccount(id, req.email(),
                encoder.encode(req.password()), role));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", user.getId().toString(),
                "email", user.getEmail(),
                "role", user.getRole().name()));
    }

    public record CreateUserRequest(String email, String password, String role) {
    }
}
