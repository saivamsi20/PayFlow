package com.payflow.tenancy;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "organizations")
public class Organization {

    public enum Kind { PLATFORM, MERCHANT, SUB_VENDOR }

    @Id
    private UUID id;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "parent_organization_id")
    private UUID parentOrganizationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Kind kind;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Organization() {
    }

    /** Merchants and sub-vendors are created by onboarding; the platform by the bootstrap. */
    public Organization(String name, UUID parentOrganizationId, Kind kind) {
        this.id = UUID.randomUUID();
        this.name = name;
        this.parentOrganizationId = parentOrganizationId;
        this.kind = kind;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public UUID getParentOrganizationId() {
        return parentOrganizationId;
    }

    public Kind getKind() {
        return kind;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
