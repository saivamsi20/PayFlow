package com.payflow.payment;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentIntentRepository extends JpaRepository<PaymentIntent, UUID> {

    Optional<PaymentIntent> findByIdAndOrganizationId(UUID id, UUID organizationId);

    List<PaymentIntent> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId, Pageable page);

    /**
     * Org-scoped list. Native with explicit CASTs: nullable filter/keyset
     * parameters must be typed server-side (PostgreSQL cannot infer an
     * untyped NULL bind), so the ":param IS NULL OR ..." pattern needs
     * CAST(? AS timestamptz / varchar / uuid).
     */
    @Query(value = """
            SELECT p.* FROM payment_intents p
            WHERE p.organization_id = :orgId
              AND (CAST(:state AS varchar) IS NULL OR p.state = :state)
            ORDER BY p.created_at DESC
            """, nativeQuery = true)
    List<PaymentIntent> pageByOrg(@Param("orgId") UUID orgId,
                                  @Param("state") String state, Pageable page);

    /** FR-3.8: keyset pagination (created_at, id), newest first. */
    @Query(value = """
            SELECT p.* FROM payment_intents p
            WHERE p.organization_id = :orgId
              AND (CAST(:state AS varchar) IS NULL OR p.state = :state)
              AND (CAST(:cursorCreatedAt AS timestamptz) IS NULL OR (p.created_at < :cursorCreatedAt
                    OR (p.created_at = :cursorCreatedAt AND p.id < CAST(:cursorId AS uuid))))
            ORDER BY p.created_at DESC, p.id DESC
            """, nativeQuery = true)
    List<PaymentIntent> pageByOrgKeyset(@Param("orgId") UUID orgId,
                                        @Param("state") String state,
                                        @Param("cursorCreatedAt") java.time.Instant cursorCreatedAt,
                                        @Param("cursorId") UUID cursorId,
                                        Pageable page);

    /** Admin cross-org read (PRD 3.2): optional organization filter, keyset pagination. */
    @Query(value = """
            SELECT p.* FROM payment_intents p
            WHERE (CAST(:orgId AS uuid) IS NULL OR p.organization_id = :orgId)
              AND (CAST(:state AS varchar) IS NULL OR p.state = :state)
              AND (CAST(:cursorCreatedAt AS timestamptz) IS NULL OR (p.created_at < :cursorCreatedAt
                    OR (p.created_at = :cursorCreatedAt AND p.id < CAST(:cursorId AS uuid))))
            ORDER BY p.created_at DESC, p.id DESC
            """, nativeQuery = true)
    List<PaymentIntent> pageForAdmin(@Param("orgId") UUID orgId,
                                     @Param("state") String state,
                                     @Param("cursorCreatedAt") java.time.Instant cursorCreatedAt,
                                     @Param("cursorId") UUID cursorId,
                                     Pageable page);
}
