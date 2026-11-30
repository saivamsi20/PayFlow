package com.payflow.tenancy;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {

    Optional<ApiKey> findByKeyHash(String keyHash);

    List<ApiKey> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId);

    List<ApiKey> findByStatusAndExpiresAtBefore(ApiKey.Status status, java.time.Instant cutoff);
}
