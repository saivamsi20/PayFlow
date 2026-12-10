package com.payflow.payment;

import com.payflow.common.json.PostgresJsonbJdbcType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcType;

import java.time.Instant;
import java.util.UUID;

/**
 * PaymentIntent (FR-3.1): six-state machine of PRD section 6. The split
 * snapshot is immutable from creation; capture stores the capture
 * transaction id and escrow amount for settlement and refunds.
 */
@Entity
@Table(name = "payment_intents")
public class PaymentIntent {

    public enum State { CREATED, AUTHORIZED, CAPTURED, SETTLED, REFUNDED, FAILED }

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(nullable = false)
    private long amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private State state;

    @Column(name = "merchant_reference", length = 64)
    private String merchantReference;

    /** Immutable copy of the active rule set (FR-3.1); jsonb bound through PostgresJsonbJdbcType. */
    @JdbcType(PostgresJsonbJdbcType.class)
    @Column(name = "split_snapshot", nullable = false, columnDefinition = "jsonb")
    private String splitSnapshot;

    @Column(name = "capture_transaction_id")
    private UUID captureTransactionId;

    @Column(name = "escrow_amount")
    private Long escrowAmount;

    @Column(name = "idempotency_key", length = 64)
    private String idempotencyKey;

    @Column(nullable = false, length = 20)
    private String operation;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PaymentIntent() {
    }

    public PaymentIntent(UUID organizationId, long amount, String currency,
                         String merchantReference, String splitSnapshot, String idempotencyKey) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.amount = amount;
        this.currency = currency;
        this.state = State.CREATED;
        this.merchantReference = merchantReference;
        this.splitSnapshot = splitSnapshot;
        this.idempotencyKey = idempotencyKey;
        this.operation = "CREATE";
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public long getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public State getState() {
        return state;
    }

    public String getMerchantReference() {
        return merchantReference;
    }

    public String getSplitSnapshot() {
        return splitSnapshot;
    }

    public UUID getCaptureTransactionId() {
        return captureTransactionId;
    }

    public Long getEscrowAmount() {
        return escrowAmount;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getOperation() {
        return operation;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void transitionTo(State next) {
        this.state = next;
        this.updatedAt = Instant.now();
    }

    public void markCaptured(UUID transactionId, long escrowAmount) {
        transitionTo(State.CAPTURED);
        this.captureTransactionId = transactionId;
        this.escrowAmount = escrowAmount;
    }
}
