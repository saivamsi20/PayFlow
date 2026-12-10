package com.payflow.tenancy.controller;

import com.payflow.common.web.PageCursor;
import com.payflow.tenancy.ApiKey;
import com.payflow.tenancy.ApiKeyRepository;
import com.payflow.tenancy.ApiKeyService;
import com.payflow.tenancy.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * API key management (FR-1.6, FR-1.8, FR-1.9) — user JWT, PA, MA and DEV
 * (PRD 3.2 row 1). Responses follow the OpenAPI ApiKey schemas; the
 * plaintext key appears exactly once, in create and rotate responses.
 */
@RestController
@RequestMapping("/v1/api-keys")
@PreAuthorize("hasAnyRole('PLATFORM_ADMIN','MERCHANT_ADMIN','DEVELOPER')")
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
        ApiKey row = apiKeys.findById(issued.id()).orElseThrow();
        Map<String, Object> body = new LinkedHashMap<>(keyView(row));
        body.put("key", issued.fullKey());   // shown exactly once (FR-1.6)
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PostMapping("/{id}/rotate")
    public ResponseEntity<Map<String, Object>> rotate(@PathVariable UUID id) {
        var issued = apiKeyService.rotate(CurrentUser.organizationId(), id);
        ApiKey fresh = apiKeys.findById(issued.id()).orElseThrow();
        Map<String, Object> body = new LinkedHashMap<>(keyView(fresh));
        body.put("key", issued.fullKey());
        body.put("rotated_from_id", issued.rotatedFromId().toString());
        body.put("previous_key_expires_at", issued.previousKeyExpiresAt().toString());
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable UUID id) {
        apiKeyService.revoke(CurrentUser.organizationId(), id);
        return ResponseEntity.noContent().build();
    }

    /** Prefix + last4 only; the plaintext key never appears again (FR-1.6). */
    @GetMapping
    public Map<String, Object> list(@RequestParam(defaultValue = "50") int limit,
                                    @RequestParam(required = false) String cursor) {
        Pageable page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        UUID org = CurrentUser.organizationId();
        List<ApiKey> rows = apiKeys.pageByOrg(org,
                c == null ? null : c.createdAt(), c == null ? null : c.id(), page);
        List<Map<String, Object>> items = rows.stream().map(ApiKeysController::keyView).toList();
        String next = null;
        if (rows.size() == Math.min(Math.max(limit, 1), 200)) {
            ApiKey last = rows.get(rows.size() - 1);
            next = PageCursor.encode(last.getCreatedAt(), last.getId());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }

    private static Map<String, Object> keyView(ApiKey k) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", k.getId().toString());
        body.put("type", k.getType().name());
        body.put("key_prefix", k.getKeyPrefix());
        body.put("last4", k.getLast4());
        body.put("status", k.getStatus().name());
        body.put("expires_at", k.getExpiresAt() == null ? null : k.getExpiresAt().toString());
        body.put("last_used_at", k.getLastUsedAt() == null ? null : k.getLastUsedAt().toString());
        body.put("created_at", k.getCreatedAt().toString());
        return body;
    }
}
