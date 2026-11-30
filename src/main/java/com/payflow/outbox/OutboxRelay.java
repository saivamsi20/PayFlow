package com.payflow.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Outbox relay (FR-5.4): polls every 500 ms, selects up to 100 PENDING
 * rows with FOR UPDATE SKIP LOCKED ordered by created_at, publishes each
 * to payflow.outbox.events with aggregate_id as the partition key, and
 * marks the row PUBLISHED only after the broker acknowledges.
 */
@Component
public class OutboxRelay {

    public static final String OUTBOX_TOPIC = "payflow.outbox.events";

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 100;

    private final OutboxEventRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final AtomicBoolean healthy = new AtomicBoolean(true);
    private final MeterRegistry meters;

    public OutboxRelay(OutboxEventRepository outbox, KafkaTemplate<String, String> kafka,
                       PlatformTransactionManager transactionManager, MeterRegistry meters,
                       @Value("${spring.application.name:payflow}") String appName) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.tx = new TransactionTemplate(transactionManager);
        this.meters = meters;
        meters.gauge("payflow_outbox_pending", outbox, o -> o.countByStatus(OutboxEvent.Status.PENDING));
    }

    public boolean isHealthy() {
        return healthy.get();
    }

    @Scheduled(fixedDelay = 500)
    public void relay() {
        List<OutboxEvent> batch = outbox.lockPending(BATCH);
        if (batch.isEmpty()) {
            healthy.set(true);
            return;
        }
        long oldestAge = outbox.findFirstByStatusOrderByCreatedAtAsc(OutboxEvent.Status.PENDING)
                .map(e -> java.time.Duration.between(e.getCreatedAt(), java.time.Instant.now())
                        .getSeconds())
                .orElse(0L);
        meters.gauge("payflow_outbox_oldest_pending_age_seconds", oldestAge);

        for (OutboxEvent event : batch) {
            try {
                // Publish only after the broker acks (get blocks, FR-5.4)
                kafka.send(OUTBOX_TOPIC, event.getAggregateId().toString(), event.getPayload())
                        .get(5, java.util.concurrent.TimeUnit.SECONDS);
                tx.executeWithoutResult(status -> outbox.findById(event.getId())
                        .ifPresent(OutboxEvent::markPublished));
                healthy.set(true);
            } catch (Exception e) {
                healthy.set(false);
                // FR-5.10: rows stay PENDING; the scheduler retries; alert on age
                log.warn("Outbox publish deferred for event {}: {}", event.getId(),
                        e.getMessage());
                return; // back off; next poll retries in created_at order
            }
        }
    }

    /** Invoked by tests and tooling for a one-shot drain. */
    public void drainOnce(UUID ignored) {
        relay();
    }
}
