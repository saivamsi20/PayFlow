package com.payflow.outbox.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.json.Json;
import com.payflow.outbox.WebhookEndpoint;
import com.payflow.outbox.WebhookEndpointService;
import com.payflow.tenancy.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Webhook endpoint management (FR-5.1, PRD 3.2 row 6): MA and DEV only.
 * The secret appears exactly once, in the create response.
 */
@RestController
@RequestMapping("/v1/webhooks/endpoints")
@PreAuthorize("hasAnyRole('MERCHANT_ADMIN','DEVELOPER')")
public class WebhookEndpointsController {

    private final WebhookEndpointService service;

    public WebhookEndpointsController(WebhookEndpointService service) {
        this.service = service;
    }

    public record CreateRequest(@NotBlank String url, @NotEmpty List<String> event_types) {
    }

    public record UpdateRequest(String status, String chaos_mode, List<String> event_types) {
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateRequest req) {
        var created = service.create(CurrentUser.organizationId(), req.url(), req.event_types());
        return ResponseEntity.status(HttpStatus.CREATED).body(view(created.endpoint(),
                created.secret()));
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return service.list(CurrentUser.organizationId()).stream()
                .map(e -> view(e, null))
                .toList();
    }

    @PatchMapping("/{id}")
    public Map<String, Object> update(@PathVariable UUID id,
                                      @Valid @RequestBody UpdateRequest req) {
        WebhookEndpoint.Status status = parseStatus(req.status());
        WebhookEndpoint.ChaosMode chaosMode = parseChaos(req.chaos_mode());
        WebhookEndpoint updated = service.update(CurrentUser.organizationId(), id,
                status, chaosMode, req.event_types());
        return view(updated, null);
    }

    private static WebhookEndpoint.Status parseStatus(String value) {
        if (value == null) {
            return null;
        }
        try {
            return WebhookEndpoint.Status.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new ApiProblemException(com.payflow.common.error.ErrorCode.VALIDATION_FAILED,
                    "status must be ACTIVE or DISABLED");
        }
    }

    private static WebhookEndpoint.ChaosMode parseChaos(String value) {
        if (value == null) {
            return null;
        }
        try {
            return WebhookEndpoint.ChaosMode.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new ApiProblemException(com.payflow.common.error.ErrorCode.VALIDATION_FAILED,
                    "chaos_mode must be NONE or FAIL_500");
        }
    }

    /** No secret and no encrypted blob ever leaves the service (FR-5.1). */
    private static Map<String, Object> view(WebhookEndpoint endpoint, String secret) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("id", endpoint.getId().toString());
        body.put("url", endpoint.getUrl());
        body.put("event_types", readTypes(endpoint));
        body.put("status", endpoint.getStatus().name());
        body.put("chaos_mode", endpoint.getChaosMode().name());
        body.put("created_at", endpoint.getCreatedAt().toString());
        if (secret != null) {
            body.put("secret", secret);
        }
        return body;
    }

    @SuppressWarnings("unchecked")
    private static List<String> readTypes(WebhookEndpoint endpoint) {
        try {
            return Json.mapper().readValue(endpoint.getEventTypes(), List.class);
        } catch (Exception e) {
            return List.of();
        }
    }
}
