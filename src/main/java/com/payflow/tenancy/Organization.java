package com.payflow.tenancy;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "organizations")
public class Organization {

    @Id
    private UUID id;
    private String name;
    private UUID parentOrganizationId;
    private Instant createdAt;

    protected Organization() {
    }

    public Organization(String name, UUID parentOrganizationId) {
        this.id = UUID.randomUUID();
        this.name = name;
        this.parentOrganizationId = parentOrganizationId;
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

    public Instant getCreatedAt() {
        return createdAt;
    }
}
