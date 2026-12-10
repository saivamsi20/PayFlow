package com.payflow.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcType;

import com.payflow.common.json.PostgresJsonbJdbcType;

import java.time.Instant;
import java.util.UUID;

/** One row per delivery attempt (FR-5.8). */
@Entity
@Table(name = "webhook_delivery_logs")
public class WebhookDeliveryLog {

    public enum Status { SUCCEEDED, RETRY_SCHEDULED, DEAD_LETTERED }

    @Id
    private UUID id;

    /** The evt_ id of the outbox payload (FR-5.2), not a uuid column. */
    @Column(name = "event_id", nullable = false, length = 64)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 32)
    private String eventType;

    /** One chain per original delivery + its retries and replays (LLD D5). */
    @Column(name = "chain_id", nullable = false)
    private UUID chainId;

    @Column(name = "endpoint_id", nullable = false)
    private UUID endpointId;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(length = 16)
    private String error;

    @Column(name = "duration_ms")
    private Integer durationMs;

    /** Headers sent on this attempt (Content-Type, signature, correlation) — never the secret. */
    @JdbcType(PostgresJsonbJdbcType.class)
    @Column(name = "request_headers", columnDefinition = "jsonb")
    private String requestHeaders;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "replayed_from_id")
    private UUID replayedFromId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected WebhookDeliveryLog() {
    }

    public WebhookDeliveryLog(String eventId, String eventType, UUID chainId, UUID endpointId,
                              UUID organizationId, int attemptNumber, Status status,
                              Integer httpStatus, String error, Integer durationMs,
                              String requestHeaders, Instant nextAttemptAt, UUID replayedFromId) {
        this.id = UUID.randomUUID();
        this.eventId = eventId;
        this.eventType = eventType;
        this.chainId = chainId;
        this.endpointId = endpointId;
        this.organizationId = organizationId;
        this.attemptNumber = attemptNumber;
        this.status = status;
        this.httpStatus = httpStatus;
        this.error = error;
        this.durationMs = durationMs;
        this.requestHeaders = requestHeaders;
        this.nextAttemptAt = nextAttemptAt;
        this.replayedFromId = replayedFromId;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public String getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public UUID getChainId() {
        return chainId;
    }

    public UUID getEndpointId() {
        return endpointId;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public Status getStatus() {
        return status;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public String getError() {
        return error;
    }

    public Integer getDurationMs() {
        return durationMs;
    }

    public String getRequestHeaders() {
        return requestHeaders;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public UUID getReplayedFromId() {
        return replayedFromId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
