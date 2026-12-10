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

    /**
     * FR-1.6 key list: newest first, keyset-paginated within one organization.
     * Native with explicit CASTs (PostgreSQL cannot infer an untyped NULL bind).
     */
    @Query(value = """
            SELECT k.* FROM api_keys k
            WHERE k.organization_id = :orgId
              AND (CAST(:cursorCreatedAt AS timestamptz) IS NULL OR (k.created_at < :cursorCreatedAt
                    OR (k.created_at = :cursorCreatedAt AND k.id < CAST(:cursorId AS uuid))))
            ORDER BY k.created_at DESC, k.id DESC
            """, nativeQuery = true)
    List<ApiKey> pageByOrg(@Param("orgId") UUID orgId,
                           @Param("cursorCreatedAt") Instant cursorCreatedAt,
                           @Param("cursorId") UUID cursorId,
                           Pageable pageable);
}
