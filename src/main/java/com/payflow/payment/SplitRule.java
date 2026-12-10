package com.payflow.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * SplitRule (FR-3.3): rows are immutable after insert; a set is replaced
 * by deactivating the current rows and inserting the new ones in one
 * transaction.
 */
@Entity
@Table(name = "split_rules")
public class SplitRule {

    public enum DestinationType { PLATFORM_FEE, ESCROW, AVAILABLE }

    public enum RuleType { PERCENTAGE, FIXED }

    @Id
    private UUID id;

    @Column(name = "organization_id", nullable = false)
    private UUID organizationId;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "destination_type", nullable = false, length = 14)
    private DestinationType destinationType;

    @Column(name = "destination_wallet_id")
    private UUID destinationWalletId;

    @Column(name = "sub_vendor_organization_id")
    private UUID subVendorOrganizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "rule_type", nullable = false, length = 10)
    private RuleType ruleType;

    @Column
    private Integer bps;

    @Column(name = "fixed_amount")
    private Long fixedAmount;

    @Column(nullable = false)
    private boolean active;

    @Column(nullable = false)
    private int ordinal;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected SplitRule() {
    }

    public SplitRule(UUID organizationId, String currency, DestinationType destinationType,
                     UUID destinationWalletId, UUID subVendorOrganizationId, RuleType ruleType,
                     Integer bps, Long fixedAmount, int ordinal) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.currency = currency;
        this.destinationType = destinationType;
        this.destinationWalletId = destinationWalletId;
        this.subVendorOrganizationId = subVendorOrganizationId;
        this.ruleType = ruleType;
        this.bps = bps;
        this.fixedAmount = fixedAmount;
        this.active = true;
        this.ordinal = ordinal;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public String getCurrency() {
        return currency;
    }

    public DestinationType getDestinationType() {
        return destinationType;
    }

    public UUID getDestinationWalletId() {
        return destinationWalletId;
    }

    public UUID getSubVendorOrganizationId() {
        return subVendorOrganizationId;
    }

    public RuleType getRuleType() {
        return ruleType;
    }

    public Integer getBps() {
        return bps;
    }

    public Long getFixedAmount() {
        return fixedAmount;
    }

    public boolean isActive() {
        return active;
    }

    public int getOrdinal() {
        return ordinal;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void deactivate() {
        this.active = false;
    }
}
