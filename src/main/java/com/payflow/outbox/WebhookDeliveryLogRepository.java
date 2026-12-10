package com.payflow.outbox;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WebhookDeliveryLogRepository extends JpaRepository<WebhookDeliveryLog, UUID> {

    /** Log inspector page (FR-5.9): newest first, filtered, keyset-paginated. */
    @Query("""
            SELECT l FROM WebhookDeliveryLog l
            WHERE l.organizationId = :orgId
              AND (:status IS NULL OR l.status = :status)
              AND (:eventType IS NULL OR l.eventType = :eventType)
              AND (:endpointId IS NULL OR l.endpointId = :endpointId)
              AND (:cursorCreatedAt IS NULL OR (l.createdAt < :cursorCreatedAt
                    OR (l.createdAt = :cursorCreatedAt AND l.id < :cursorId)))
            ORDER BY l.createdAt DESC, l.id DESC
            """)
    List<WebhookDeliveryLog> pageForOrg(@Param("orgId") UUID orgId,
                                        @Param("status") WebhookDeliveryLog.Status status,
                                        @Param("eventType") String eventType,
                                        @Param("endpointId") UUID endpointId,
                                        @Param("cursorCreatedAt") Instant cursorCreatedAt,
                                        @Param("cursorId") UUID cursorId,
                                        Pageable page);

    Optional<WebhookDeliveryLog> findByIdAndOrganizationId(UUID id, UUID organizationId);

    long countByEventIdAndEndpointId(String eventId, UUID endpointId);

    List<WebhookDeliveryLog> findByEventIdOrderByAttemptNumberAsc(String eventId);

    List<WebhookDeliveryLog> findByEndpointIdOrderByCreatedAtDesc(UUID endpointId, Pageable page);
}
