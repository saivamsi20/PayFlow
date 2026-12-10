package com.payflow.tenancy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * API key row (FR-1.6): only the SHA-256 hash, a 12-char prefix and the
 * last 4 characters are stored. The plaintext key is returned exactly once
 * at creation and never appears in logs or later responses.
 */
@Entity
@Table(name = "api_keys")
public class ApiKey {

    public enum Type { PUBLISHABLE, SECRET }

    public enum Status { ACTIVE, REVOKED, EXPIRED }

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Type type;

    @Column(name = "key_hash", nullable = false, length = 64)
    private String keyHash;

    @Column(name = "key_prefix", nullable = false, length = 12)
    private String keyPrefix;

    @Column(name = "last4", nullable = false, length = 4)
    private String last4;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ApiKey() {
    }

    public ApiKey(UUID organizationId, Type type, String keyHash, String keyPrefix, String last4) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.type = type;
        this.keyHash = keyHash;
        this.keyPrefix = keyPrefix;
        this.last4 = last4;
        this.status = Status.ACTIVE;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public Type getType() {
        return type;
    }

    public String getKeyHash() {
        return keyHash;
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public String getLast4() {
        return last4;
    }

    public Status getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public void setLastUsedAt(Instant lastUsedAt) {
        this.lastUsedAt = lastUsedAt;
    }

    public void revoke() {
        this.status = Status.REVOKED;
    }

    public void expire() {
        this.status = Status.EXPIRED;
    }

    /**
     * ACTIVE and not past expires_at (FR-1.8). A rotated key stays ACTIVE for
     * its 24-hour grace period and is rejected from the moment expires_at
     * passes, whether or not the expiry sweep has flipped its status yet.
     */
    public boolean isUsable(Instant now) {
        return status == Status.ACTIVE && (expiresAt == null || now.isBefore(expiresAt));
    }
}
