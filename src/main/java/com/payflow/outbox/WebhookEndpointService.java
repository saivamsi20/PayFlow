package com.payflow.outbox;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Webhook endpoint management (FR-5.1): at most 5 endpoints per
 * organization, https (http on localhost), the event catalog or "*", the
 * secret shown once and stored AES-256-GCM, and a chaos toggle that is
 * honored only while chaos is enabled (FR-7.8).
 */
@Service
public class WebhookEndpointService {

    public static final int MAX_ENDPOINTS_PER_ORG = 5;
    /** FR-5.2 catalog plus the wildcard. */
    public static final Set<String> EVENT_CATALOG = Set.of(
            "payment_intent.created", "payment_intent.authorized", "payment_intent.captured",
            "payment_intent.settled", "payment_intent.refunded", "payment_intent.failed",
            "wallet.withdrawal.completed", "*");

    private final WebhookEndpointRepository endpoints;
    private final SecretCrypto crypto;
    private final com.payflow.common.chaos.ChaosGuard chaosGuard;

    public WebhookEndpointService(WebhookEndpointRepository endpoints, SecretCrypto crypto,
                                  com.payflow.common.chaos.ChaosGuard chaosGuard) {
        this.endpoints = endpoints;
        this.crypto = crypto;
        this.chaosGuard = chaosGuard;
    }

    public record CreatedEndpoint(WebhookEndpoint endpoint, String secret) {
    }

    @Transactional
    public CreatedEndpoint create(UUID organizationId, String url, List<String> eventTypes) {
        validateEventTypes(eventTypes);
        validateUrl(url);
        if (endpoints.countByOrganizationId(organizationId) >= MAX_ENDPOINTS_PER_ORG) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "An organization may have at most " + MAX_ENDPOINTS_PER_ORG + " endpoints");
        }
        String secret = SecretCrypto.newSecret();
        WebhookEndpoint endpoint = new WebhookEndpoint(organizationId, url,
                com.payflow.common.json.Json.write(eventTypes), crypto.encrypt(secret));
        return new CreatedEndpoint(endpoints.save(endpoint), secret);
    }

    @Transactional(readOnly = true)
    public List<WebhookEndpoint> list(UUID organizationId) {
        return endpoints.findByOrganizationIdOrderByCreatedAtDesc(organizationId);
    }

    @Transactional
    public WebhookEndpoint update(UUID organizationId, UUID id, WebhookEndpoint.Status status,
                                  WebhookEndpoint.ChaosMode chaosMode, List<String> eventTypes) {
        WebhookEndpoint endpoint = load(organizationId, id);
        if (chaosMode != null && chaosMode != endpoint.getChaosMode()) {
            chaosGuard.requireEnabled();   // FR-7.8: 403 CHAOS_DISABLED while chaos is off
        }
        if (status != null) {
            endpoint.setStatus(status);
        }
        if (chaosMode != null) {
            endpoint.setChaosMode(chaosMode);
        }
        if (eventTypes != null) {
            validateEventTypes(eventTypes);
            endpoint.setEventTypes(com.payflow.common.json.Json.write(eventTypes));
        }
        return endpoints.save(endpoint);
    }

    private WebhookEndpoint load(UUID organizationId, UUID id) {
        WebhookEndpoint endpoint = endpoints.findById(id)
                .orElseThrow(ApiProblemException::notFound);
        if (!endpoint.getOrganizationId().equals(organizationId)) {
            throw ApiProblemException.notFound();   // FR-1.10: cross-tenant is 404
        }
        return endpoint;
    }

    private static void validateEventTypes(List<String> eventTypes) {
        if (eventTypes == null || eventTypes.isEmpty() || eventTypes.size() > 7
                || eventTypes.stream().anyMatch(t -> !EVENT_CATALOG.contains(t))) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "event_types must be 1 to 7 values from the FR-5.2 catalog or \"*\"");
        }
    }

    private static void validateUrl(String url) {
        boolean ok = url != null && url.length() <= 2048
                && (url.startsWith("https://")
                || url.matches("^http://(localhost|127\\.0\\.0\\.1)(:\\d+)?(/.*)?$"));
        if (!ok) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "url must use https (plain http only on localhost)");
        }
    }
}
