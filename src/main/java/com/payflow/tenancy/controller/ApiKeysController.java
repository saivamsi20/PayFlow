package com.payflow.tenancy.controller;

import com.payflow.tenancy.ApiKey;
import com.payflow.tenancy.ApiKeyRepository;
import com.payflow.tenancy.ApiKeyService;
import com.payflow.tenancy.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** API key management (FR-1.6, FR-1.8, FR-1.9) — user JWT only, MA and DEV. */
@RestController
@RequestMapping("/v1/api-keys")
@PreAuthorize("hasAnyRole('MERCHANT_ADMIN','DEVELOPER')")
public class ApiKeysController {

    private final ApiKeyService apiKeyService;
    private final ApiKeyRepository apiKeys;

    public ApiKeysController(ApiKeyService apiKeyService, ApiKeyRepository apiKeys) {
        this.apiKeyService = apiKeyService;
        this.apiKeys = apiKeys;
    }

    public record CreateKeyRequest(@NotBlank String type) {
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateKeyRequest req) {
        ApiKey.Type type;
        try {
            type = ApiKey.Type.valueOf(req.type());
        } catch (IllegalArgumentException e) {
            throw new com.payflow.common.error.ApiProblemException(
                    com.payflow.common.error.ErrorCode.VALIDATION_FAILED,
                    "type must be PUBLISHABLE or SECRET");
        }
        var issued = apiKeyService.create(CurrentUser.organizationId(), type);
        // The plaintext key appears exactly once in this response (FR-1.6).
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", issued.id().toString(),
                "type", type.name(),
                "key", issued.fullKey()));
    }

    @PostMapping("/{id}/rotate")
    public ResponseEntity<Map<String, Object>> rotate(@PathVariable UUID id) {
        var issued = apiKeyService.rotate(CurrentUser.organizationId(), id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", issued.id().toString(),
                "key", issued.fullKey()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable UUID id) {
        apiKeyService.revoke(CurrentUser.organizationId(), id);
        return ResponseEntity.noContent().build();
    }

    /** Prefix + last4 only; the plaintext key never appears again (FR-1.6). */
    @GetMapping
    public List<Map<String, Object>> list() {
        UUID org = CurrentUser.organizationId();
        return apiKeys.findByOrganizationIdOrderByCreatedAtDesc(org).stream()
                .<Map<String, Object>>map(k -> Map.of(
                        "id", k.getId().toString(),
                        "type", k.getType().name(),
                        "keyPrefix", k.getKeyPrefix(),
                        "last4", k.getLast4(),
                        "status", k.getStatus().name(),
                        "expiresAt", String.valueOf(k.getExpiresAt()),
                        "createdAt", k.getCreatedAt().toString()))
                .toList();
    }
}
