package com.payflow.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * WebhookEndpoint (FR-5.1): at most 5 per organization (service-checked);
 * https URLs (http on localhost in dev); secret stored AES-256-GCM because
 * HMAC signing needs the plaintext at send time.
 */
@Entity
@Table(name = "webhook_endpoints")
public class WebhookEndpoint {

    public enum ChaosMode { NONE, FAIL_500 }

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(nullable = false)
    private String url;

    /** JSON array of event types or ["*"]. */
    @Column(name = "event_types", nullable = false, columnDefinition = "jsonb")
    private String eventTypes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "secret_encrypted", nullable = false)
    private byte[] secretEncrypted;

    @Enumerated(EnumType.STRING)
    @Column(name = "chaos_mode", nullable = false)
    private ChaosMode chaosMode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public enum Status { ACTIVE, DISABLED }

    protected WebhookEndpoint() {
    }

    public WebhookEndpoint(UUID organizationId, String url, String eventTypesJson,
                           byte[] secretEncrypted) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.url = url;
        this.eventTypes = eventTypesJson;
        this.status = Status.ACTIVE;
        this.secretEncrypted = secretEncrypted;
        this.chaosMode = ChaosMode.NONE;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public String getUrl() {
        return url;
    }

    public String getEventTypes() {
        return eventTypes;
    }

    public Status getStatus() {
        return status;
    }

    public byte[] getSecretEncrypted() {
        return secretEncrypted;
    }

    public ChaosMode getChaosMode() {
        return chaosMode;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setChaosMode(ChaosMode mode) {
        this.chaosMode = mode;
    }

    public boolean subscribesTo(String eventType) {
        java.util.List<String> types = com.payflow.common.json.Json.read(this.eventTypes,
                java.util.List.class);
        return types.contains("*") || types.contains(eventType);
    }
}
