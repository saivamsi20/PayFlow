package com.payflow.outbox;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Relay poll (FR-5.4): FOR UPDATE SKIP LOCKED, oldest first, bounded
     * batches so concurrent relay workers never double-publish a row.
     */
    @Query(value = "SELECT * FROM outbox_events WHERE status = 'PENDING' "
            + "ORDER BY created_at ASC LIMIT :limit FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<OutboxEvent> lockPending(@Param("limit") int limit);

    Optional<OutboxEvent> findFirstByStatusOrderByCreatedAtAsc(OutboxEvent.Status status);

    /** Replay lookup (FR-5.9): the evt_ id lives inside the JSONB payload. */
    @Query(value = "SELECT * FROM outbox_events WHERE payload->>'id' = :eventId LIMIT 1",
            nativeQuery = true)
    Optional<OutboxEvent> findByEventId(@Param("eventId") String eventId);

    List<OutboxEvent> findByAggregateIdOrderByCreatedAtAsc(UUID aggregateId);

    /** History for a page of intents in one query. */
    List<OutboxEvent> findByAggregateIdInOrderByCreatedAtAscIdAsc(java.util.Collection<UUID> aggregateIds);

    long countByStatus(OutboxEvent.Status status);
}
