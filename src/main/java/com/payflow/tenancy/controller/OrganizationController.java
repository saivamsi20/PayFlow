package com.payflow.tenancy.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.ledger.WalletRepository;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.OnboardingService;
import com.payflow.tenancy.UserAccount;
import com.payflow.tenancy.UserRepository;
import com.payflow.tenancy.dto.OnboardOrganizationRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Organization onboarding and sub-vendors (FR-1.1, FR-1.4). Responses follow
 * the OpenAPI OrganizationOnboardingResponse schema: organization (with
 * kind), the owner user and the four wallets.
 */
@RestController
@RequestMapping("/v1/organizations")
public class OrganizationController {

    private final OnboardingService onboarding;
    private final UserRepository users;
    private final WalletRepository wallets;

    public OrganizationController(OnboardingService onboarding, UserRepository users,
                                  WalletRepository wallets) {
        this.onboarding = onboarding;
        this.users = users;
        this.wallets = wallets;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> onboard(@Valid @RequestBody OnboardOrganizationRequest req) {
        var created = onboarding.onboard(req.name(), req.ownerEmail(), req.password(), null);
        return ResponseEntity.status(HttpStatus.CREATED).body(onboardingView(created));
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
        return ResponseEntity.status(HttpStatus.CREATED).body(onboardingView(created));
    }

    private Map<String, Object> onboardingView(OnboardingService.CreatedOrganization created) {
        Map<String, Object> organization = new LinkedHashMap<>();
        organization.put("id", created.organizationId().toString());
        organization.put("parent_organization_id", created.parentOrganizationId() == null
                ? null : created.parentOrganizationId().toString());
        organization.put("name", created.name());
        organization.put("kind", created.kind().name());
        organization.put("created_at", created.createdAt().toString());

        UserAccount owner = users.findById(created.ownerUserId()).orElseThrow();
        Map<String, Object> user = UsersController.userView(owner);

        List<Map<String, Object>> walletList = wallets.findByOrganizationId(
                        created.organizationId()).stream()
                .map(w -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("id", w.getId().toString());
                    body.put("type", w.getType().name());
                    body.put("currency", w.getCurrency());
                    body.put("cached_balance", w.getCachedBalance());
                    return (Map<String, Object>) body;
                })
                .toList();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("organization", organization);
        body.put("user", user);
        body.put("wallets", walletList);
        return body;
    }
}
