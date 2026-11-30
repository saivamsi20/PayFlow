package com.payflow.outbox;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface WebhookDeliveryLogRepository extends JpaRepository<WebhookDeliveryLog, UUID> {

    @Query("""
            SELECT l FROM WebhookDeliveryLog l
            WHERE l.organizationId = :orgId
              AND (:status IS NULL OR l.status = :status)
              AND (:eventId IS NULL OR l.eventId = :eventId)
              AND (:endpointId IS NULL OR l.endpointId = :endpointId)
            ORDER BY l.createdAt DESC
            """)
    List<WebhookDeliveryLog> search(@Param("orgId") UUID orgId,
                                    @Param("status") WebhookDeliveryLog.Status status,
                                    @Param("eventId") String eventId,
                                    @Param("endpointId") UUID endpointId,
                                    Pageable page);

    long countByEventIdAndEndpointId(String eventId, UUID endpointId);

    List<WebhookDeliveryLog> findByEventIdOrderByAttemptNumberAsc(String eventId);

    List<WebhookDeliveryLog> findByEndpointIdOrderByCreatedAtDesc(UUID endpointId, Pageable page);
}
