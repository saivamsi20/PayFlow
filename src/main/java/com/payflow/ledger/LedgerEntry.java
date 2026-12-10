package com.payflow.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * LedgerEntry (FR-2.2 - FR-2.4): balanced, immutable rows. One posting
 * groups rows by transaction_id with SUM(CREDIT) - SUM(DEBIT) = 0. Rows
 * without a wallet carry external_ref EXTERNAL_PAYER / EXTERNAL_PAYOUT.
 */
@Entity
@Table(name = "ledger_entries")
public class LedgerEntry {

    public enum Direction { DEBIT, CREDIT }

    @Id
    private UUID id;

    @Column(name = "transaction_id", nullable = false)
    private UUID transactionId;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 6)
    private Direction direction;

    @Column(nullable = false)
    private long amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "wallet_id")
    private UUID walletId;

    @Column(name = "external_ref", length = 16)
    private String externalRef;

    @Column(name = "payment_intent_id")
    private UUID paymentIntentId;

    @Column(name = "reverses_transaction_id")
    private UUID reversesTransactionId;

    @Column(name = "idempotency_key", length = 64)
    private String idempotencyKey;

    @Column(length = 20)
    private String operation;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerEntry() {
    }

    public LedgerEntry(UUID transactionId, UUID organizationId, Direction direction, long amount,
                       String currency, UUID walletId, String externalRef, UUID paymentIntentId,
                       UUID reversesTransactionId, String idempotencyKey, String operation) {
        this.id = UUID.randomUUID();
        this.transactionId = transactionId;
        this.organizationId = organizationId;
        this.direction = direction;
        this.amount = amount;
        this.currency = currency;
        this.walletId = walletId;
        this.externalRef = externalRef;
        this.paymentIntentId = paymentIntentId;
        this.reversesTransactionId = reversesTransactionId;
        this.idempotencyKey = idempotencyKey;
        this.operation = operation;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getTransactionId() {
        return transactionId;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public Direction getDirection() {
        return direction;
    }

    public long getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public UUID getWalletId() {
        return walletId;
    }

    public String getExternalRef() {
        return externalRef;
    }

    public UUID getPaymentIntentId() {
        return paymentIntentId;
    }

    public UUID getReversesTransactionId() {
        return reversesTransactionId;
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

    public long signedAmount() {
        return direction == Direction.CREDIT ? amount : -amount;
    }
}
