package com.payflow.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.payflow.common.json.Json;
import com.payflow.outbox.WebhookDeliveryLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * First-attempt delivery worker (FR-5.5): a Kafka consumer on the outbox
 * topic resolves the subscribed endpoints for each event and sends one
 * attempt per endpoint; failures move to the retry topics through the
 * {@link WebhookRetryRouter}. Each endpoint gets its own chain id (LLD D5),
 * duplicates of an already-attempted event are skipped (FR-5.4), and the
 * offset is committed once every attempt of the record is logged and routed.
 */
@Component
public class WebhookDeliveryListener {

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryListener.class);

    private final WebhookEndpointRepository endpoints;
    private final WebhookAttemptExecutor executor;
    private final WebhookRetryRouter router;
    private final WebhookDeliveryLogRepository logs;
    private final ExecutorService virtualThreads = Executors.newVirtualThreadPerTaskExecutor();

    public WebhookDeliveryListener(WebhookEndpointRepository endpoints,
                                   WebhookAttemptExecutor executor,
                                   WebhookRetryRouter router,
                                   WebhookDeliveryLogRepository logs) {
        this.endpoints = endpoints;
        this.executor = executor;
        this.router = router;
        this.logs = logs;
    }

    public record Task(String eventId, String eventType, UUID organizationId, String payload,
                       UUID chainId, int attemptNumber, UUID replayedFromId,
                       String correlationId) {

        /** The same delivery, to be executed as the next attempt (FR-5.7). */
        public Task nextAttempt() {
            return new Task(eventId, eventType, organizationId, payload, chainId,
                    attemptNumber + 1, replayedFromId, correlationId);
        }
    }

    @KafkaListener(id = "payflow-webhook-delivery", topics = OutboxRelay.OUTBOX_TOPIC)
    public void onEvent(String message, Acknowledgment ack,
                        @Header(name = "X-Correlation-ID", required = false) String correlationId) {
        JsonNode event;
        try {
            event = Json.mapper().readTree(message);
        } catch (Exception e) {
            // Nothing can rebuild this delivery; log and move on (FR-5.11)
            log.warn("Discarding malformed outbox record: {}", e.getMessage());
            if (ack != null) {
                ack.acknowledge();
            }
            return;
        }
        String eventId = event.path("id").asText();
        String eventType = event.path("type").asText();
        UUID organizationId;
        try {
            organizationId = UUID.fromString(event.path("organization_id").asText());
        } catch (IllegalArgumentException e) {
            log.warn("Discarding outbox record without organization_id: {}", eventId);
            if (ack != null) {
                ack.acknowledge();
            }
            return;
        }

        List<Future<?>> attempts = new ArrayList<>();
        for (WebhookEndpoint endpoint : endpoints
                .findByOrganizationIdAndStatus(organizationId,
                        WebhookEndpoint.Status.ACTIVE)) {
            if (!endpoint.subscribesTo(eventType)) {
                continue;
            }
            // FR-5.4: a redelivered record must not re-attempt a live chain.
            if (logs.countByEventIdAndEndpointId(eventId, endpoint.getId()) > 0) {
                continue;
            }
            Task task = new Task(eventId, eventType, organizationId, message,
                    UUID.randomUUID(), 1, null,
                    // PRD 7.6 (Correlation): outbound webhook requests carry a
                    // non-blank X-Correlation-ID; events created outside an HTTP
                    // request have none, so the chain generates one UUIDv4 that
                    // every attempt (including retries) reuses.
                    correlationId == null || correlationId.isBlank()
                            ? UUID.randomUUID().toString() : correlationId);
            // First attempts for one intent keep order via the partition
            // key; per-endpoint attempts run on virtual threads (FR-5.5).
            attempts.add(virtualThreads.submit(() -> runAttempt(task, endpoint.getId())));
        }
        try {
            for (Future<?> attempt : attempts) {
                attempt.get();
            }
        } catch (Exception e) {
            // Infrastructure failure while logging an attempt: leave the offset
            // uncommitted so the record is redelivered (at-least-once).
            log.warn("Outbox event processing deferred: {}", e.getMessage());
            return;
        }
        // Every attempt is logged and any next publish succeeded (FR-5.5).
        if (ack != null) {
            ack.acknowledge();
        }
    }

    void runAttempt(Task task, UUID endpointId) {
        MDC.put("correlationId", task.correlationId() == null ? "" : task.correlationId());
        try {
            byte[] body = task.payload().getBytes(StandardCharsets.UTF_8);
            WebhookAttemptExecutor.AttemptResult result = executor.attempt(task.eventId(),
                    task.eventType(), task.chainId(), endpointId, task.organizationId(),
                    task.attemptNumber(), body, task.replayedFromId());
            if (!result.success()) {
                router.afterFailure(task, endpointId);
            }
        } finally {
            MDC.clear();
        }
    }
}
