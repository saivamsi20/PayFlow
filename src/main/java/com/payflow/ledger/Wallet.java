package com.payflow.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * Wallet (FR-2.1): unique per (organization, type, currency); cached_balance
 * is BIGINT minor units and changes only through LedgerPostingService in the
 * same transaction as the entries that justify it (FR-2.5). The database
 * CHECK keeps it non-negative; @Version provides the optimistic lock
 * (FR-4.7).
 */
@Entity
@Table(name = "wallets")
public class Wallet {

    public enum WalletType { ESCROW, AVAILABLE, PLATFORM_FEE }

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 14)
    private WalletType type;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "cached_balance", nullable = false)
    private long cachedBalance;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Wallet() {
    }

    public Wallet(UUID organizationId, WalletType type, String currency) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.type = type;
        this.currency = currency;
        this.cachedBalance = 0L;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public WalletType getType() {
        return type;
    }

    public String getCurrency() {
        return currency;
    }

    public long getCachedBalance() {
        return cachedBalance;
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Only LedgerPostingService may call this (ArchUnit-enforced, FR-2.2). */
    void credit(long amount) {
        this.cachedBalance += amount;
    }

    /** Only LedgerPostingService may call this (ArchUnit-enforced, FR-2.2). */
    void debit(long amount) {
        this.cachedBalance -= amount;
    }
}
