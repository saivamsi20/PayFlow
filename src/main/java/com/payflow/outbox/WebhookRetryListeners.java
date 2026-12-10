package com.payflow.outbox;

import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.TimeUnit;

/**
 * Retry topic consumers (FR-5.7): payflow.webhooks.retry.1m/.5m/.30m/.2h
 * hold records until due, then run the NEXT attempt (the envelope carries
 * attempt + 1); the fifth failure goes to payflow.webhooks.dlq through the
 * {@link WebhookRetryRouter}. Kafka offsets commit only after the attempt is
 * logged and any next publish succeeded (FR-5.5).
 */
@Component
public class WebhookRetryListeners {

    private final DelayQueue<DeferredDelivery> queue = new DelayQueue<>();
    private final WebhookAttemptExecutor executor;
    private final WebhookRetryRouter router;
    private final Thread worker;
    private volatile boolean running = true;

    public WebhookRetryListeners(WebhookAttemptExecutor executor, WebhookRetryRouter router) {
        this.executor = executor;
        this.router = router;
        this.worker = Thread.ofVirtual().name("webhook-retry-worker").start(this::drainQueue);
    }

    @PreDestroy
    void stop() {
        running = false;
        worker.interrupt();
    }

    public record DeferredDelivery(WebhookDeliveryListener.Task task, UUID endpointId,
                                   Acknowledgment ack, Instant dueAt) implements Delayed {

        @Override
        public long getDelay(TimeUnit unit) {
            long millis = dueAt.toEpochMilli() - System.currentTimeMillis();
            return unit.convert(millis, TimeUnit.MILLISECONDS);
        }

        @Override
        public int compareTo(Delayed other) {
            return Long.compare(getDelay(TimeUnit.MILLISECONDS),
                    other.getDelay(TimeUnit.MILLISECONDS));
        }
    }

    @KafkaListener(id = "payflow-retry-1m", topics = WebhookRetryPolicy.TOPIC_RETRY_1M)
    public void onRetry1m(String message, Acknowledgment ack) {
        enqueue(message, ack);
    }

    @KafkaListener(id = "payflow-retry-5m", topics = WebhookRetryPolicy.TOPIC_RETRY_5M)
    public void onRetry5m(String message, Acknowledgment ack) {
        enqueue(message, ack);
    }

    @KafkaListener(id = "payflow-retry-30m", topics = WebhookRetryPolicy.TOPIC_RETRY_30M)
    public void onRetry30m(String message, Acknowledgment ack) {
        enqueue(message, ack);
    }

    @KafkaListener(id = "payflow-retry-2h", topics = WebhookRetryPolicy.TOPIC_RETRY_2H)
    public void onRetry2h(String message, Acknowledgment ack) {
        enqueue(message, ack);
    }

    /** Manual replay starts a fresh chain at attempt 1 (FR-5.9). */
    @KafkaListener(id = "payflow-replay", topics = WebhookRetryPolicy.TOPIC_REPLAY)
    public void onReplay(String message, Acknowledgment ack) {
        try {
            RetryEnvelope envelope = RetryEnvelope.fromJson(message);
            run(envelope.task(), envelope.endpointId(), ack);
        } catch (Exception e) {
            router.deadLetterRaw(message);
            if (ack != null) {
                ack.acknowledge();
            }
        }
    }

    private void enqueue(String message, Acknowledgment ack) {
        try {
            RetryEnvelope envelope = RetryEnvelope.fromJson(message);
            Instant scheduledAt = Instant.ofEpochMilli(envelope.scheduledAt());
            if (scheduledAt.isAfter(Instant.now())) {
                queue.put(new DeferredDelivery(envelope.task(), envelope.endpointId(), ack,
                        scheduledAt));
            } else {
                run(envelope.task(), envelope.endpointId(), ack);
            }
        } catch (Exception e) {
            // Malformed record: dead-letter rather than loop forever
            router.deadLetterRaw(message);
            if (ack != null) {
                ack.acknowledge();
            }
        }
    }

    private void drainQueue() {
        while (running) {
            try {
                DeferredDelivery delivery = queue.take();
                if (!running) {
                    break;
                }
                run(delivery.task(), delivery.endpointId(), delivery.ack());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                LoggerFactory.getLogger(WebhookRetryListeners.class)
                        .warn("Retry processing deferred: {}", e.getMessage());
            }
        }
    }

    private void run(WebhookDeliveryListener.Task task, UUID endpointId, Acknowledgment ack) {
        byte[] body = task.payload().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        WebhookAttemptExecutor.AttemptResult result = executor.attempt(task.eventId(),
                task.eventType(), task.chainId(), endpointId, task.organizationId(),
                task.attemptNumber(), body, task.replayedFromId());
        if (!result.success()) {
            router.afterFailure(task, endpointId);
        }
        if (ack != null) {
            ack.acknowledge();
        }
    }
}
