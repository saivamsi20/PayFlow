package com.payflow.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outbox relay (FR-5.4): polls every 500 ms, selects up to 100 PENDING
 * rows with FOR UPDATE SKIP LOCKED ordered by created_at, publishes each
 * to payflow.outbox.events with aggregate_id as the partition key and the
 * correlation id as a Kafka message header (PRD 7.5), and marks the row
 * PUBLISHED only after the broker acknowledges. FR-5.10: while the broker
 * is down the relay backs off 1 s doubling to a 30 s cap.
 *
 * Decision D8: the SKIP LOCKED selection, the publish and the status
 * update share one relay-only READ_COMMITTED transaction. Repository calls
 * outside a transaction run read-only in Spring Data JPA, where PostgreSQL
 * rejects FOR UPDATE ("cannot execute SELECT FOR UPDATE in a read-only
 * transaction"), and a lock released before the publish would let two relay
 * workers double-send a row. Rows are marked in the persistence context and
 * flushed by the commit; anything not acked stays PENDING for the next poll.
 */
@Component
public class OutboxRelay {

    public static final String OUTBOX_TOPIC = "payflow.outbox.events";
    public static final String CORRELATION_HEADER = "X-Correlation-ID";

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    static final int BATCH = 100;
    private static final long BACKOFF_START_MS = 1_000;
    private static final long BACKOFF_CAP_MS = 30_000;

    private final OutboxEventRepository outbox;
    private final KafkaPublisher kafka;
    private final TransactionTemplate tx;
    private final AtomicBoolean healthy = new AtomicBoolean(true);
    private final AtomicLong oldestPendingAgeSeconds = new AtomicLong();
    private volatile Instant nextRunAt = Instant.EPOCH;
    private final AtomicLong consecutiveFailures = new AtomicLong();

    /** Narrow port over KafkaTemplate so the relay can be exercised without a broker. */
    public interface KafkaPublisher {
        java.util.concurrent.CompletableFuture<org.springframework.kafka.support.SendResult<String, String>>
        send(String topic, String key, String payload, String correlationId);
    }

    private record RelayOutcome(int published, boolean failed) {
    }

    @Autowired
    public OutboxRelay(OutboxEventRepository outbox,
                       org.springframework.kafka.core.KafkaTemplate<String, String> kafka,
                       PlatformTransactionManager transactionManager, MeterRegistry meters) {
        this(outbox, (topic, key, payload, correlationId) -> {
            ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, payload);
            if (correlationId != null && !correlationId.isBlank()) {
                record.headers().add(CORRELATION_HEADER,
                        correlationId.getBytes(StandardCharsets.UTF_8));
            }
            return kafka.send(record);
        }, transactionManager, meters);
    }

    OutboxRelay(OutboxEventRepository outbox, KafkaPublisher kafka,
                PlatformTransactionManager transactionManager, MeterRegistry meters) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.tx.setTimeout(15);            // holds row locks only while the broker acks
        meters.gauge("payflow_outbox_pending", outbox, o -> o.countByStatus(OutboxEvent.Status.PENDING));
        meters.gauge("payflow_outbox_oldest_pending_age_seconds", oldestPendingAgeSeconds);
    }

    public boolean isHealthy() {
        return healthy.get();
    }

    @Scheduled(fixedDelay = 500)
    public void relay() {
        if (Instant.now().isBefore(nextRunAt)) {
            return;                        // FR-5.10: doubling backoff between retries
        }
        relayBatch();
    }

    private void relayBatch() {
        RelayOutcome outcome = tx.execute(status -> {
            List<OutboxEvent> batch = outbox.lockPending(BATCH);
            if (batch.isEmpty()) {
                return new RelayOutcome(0, false);
            }
            int published = 0;
            for (OutboxEvent event : batch) {
                try {
                    // Publish only after the broker acks (get blocks, FR-5.4)
                    kafka.send(OUTBOX_TOPIC, event.getAggregateId().toString(),
                            event.getPayload(), event.getCorrelationId()).get(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    // FR-5.10: the acked prefix is marked, the rest stays PENDING
                    // and the next poll retries in created_at order.
                    log.warn("Outbox publish deferred after {} row(s): {}", published,
                            e.getMessage());
                    return new RelayOutcome(published, true);
                }
                event.markPublished();     // managed entity: UPDATE on commit
                published++;
            }
            return new RelayOutcome(published, false);
        });
        if (outcome.failed()) {
            long failures = consecutiveFailures.incrementAndGet();
            long backoffMs = Math.min(BACKOFF_CAP_MS,
                    BACKOFF_START_MS << Math.min(failures - 1, 5));
            nextRunAt = Instant.now().plusMillis(backoffMs);
            healthy.set(false);
        } else {
            consecutiveFailures.set(0);
            nextRunAt = Instant.EPOCH;
            healthy.set(true);
        }
        refreshOldestPendingAge(outcome.published() == 0 && !outcome.failed());
    }

    private void refreshOldestPendingAge(boolean idle) {
        if (idle) {
            oldestPendingAgeSeconds.set(0);
            return;
        }
        outbox.findFirstByStatusOrderByCreatedAtAsc(OutboxEvent.Status.PENDING)
                .map(e -> Duration.between(e.getCreatedAt(), Instant.now()).getSeconds())
                .ifPresentOrElse(oldestPendingAgeSeconds::set, () -> oldestPendingAgeSeconds.set(0));
    }

    /** Invoked by tests and tooling for a one-shot drain that ignores the backoff. */
    public void drainOnce(UUID ignored) {
        relayBatch();
    }
}
