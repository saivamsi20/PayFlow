package com.payflow.tenancy;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {

    Optional<ApiKey> findByKeyHash(String keyHash);

    List<ApiKey> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId);

    List<ApiKey> findByStatusAndExpiresAtBefore(ApiKey.Status status, java.time.Instant cutoff);

    /** FR-1.6 key list: newest first, keyset-paginated within one organization. */
    @Query("""
            SELECT k FROM ApiKey k
            WHERE k.organizationId = :orgId
              AND (:cursorCreatedAt IS NULL OR (k.createdAt < :cursorCreatedAt
                    OR (k.createdAt = :cursorCreatedAt AND k.id < :cursorId)))
            ORDER BY k.createdAt DESC, k.id DESC
            """)
    List<ApiKey> pageByOrg(@Param("orgId") UUID orgId,
                           @Param("cursorCreatedAt") Instant cursorCreatedAt,
                           @Param("cursorId") UUID cursorId,
                           Pageable pageable);
}
