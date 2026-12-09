package com.payflow.tenancy;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

public interface OrganizationRepository extends JpaRepository<Organization, UUID> {

    Optional<Organization> findByName(String name);

    /** The PLATFORM organization seeds the PLATFORM_FEE wallets (FR-1.2, FR-3.3 rule 2). */
    @Query("select o.id from Organization o where o.kind = com.payflow.tenancy.Organization$Kind.PLATFORM")
    Optional<UUID> findPlatformOrganizationId();
}
