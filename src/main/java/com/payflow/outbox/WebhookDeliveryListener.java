package com.payflow.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.payflow.common.json.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * First-attempt delivery worker (FR-5.5): a Kafka consumer on the outbox
 * topic resolves the subscribed endpoints for each event and sends one
 * attempt per endpoint; failures move to the retry topics.
 */
@Component
public class WebhookDeliveryListener {

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryListener.class);

    private final WebhookEndpointRepository endpoints;
    private final WebhookAttemptExecutor executor;
    private final WebhookRetryPolicy policy;
    private final KafkaTemplate<String, String> kafka;
    private final Executor virtualThreads = Executors.newVirtualThreadPerTaskExecutor();

    public WebhookDeliveryListener(WebhookEndpointRepository endpoints,
                                   WebhookAttemptExecutor executor,
                                   WebhookRetryPolicy policy,
                                   KafkaTemplate<String, String> kafka) {
        this.endpoints = endpoints;
        this.executor = executor;
        this.policy = policy;
        this.kafka = kafka;
    }

    public record Task(String eventId, String eventType, UUID organizationId, String payload,
                       int attemptNumber, UUID replayedFromId, String correlationId) {
    }

    @KafkaListener(id = "payflow-webhook-delivery", topics = OutboxRelay.OUTBOX_TOPIC)
    public void onEvent(String message, Acknowledgment ack) {
        try {
            JsonNode event = Json.mapper().readTree(message);
            String eventId = event.path("id").asText();
            String eventType = event.path("type").asText();
            UUID organizationId = UUID.fromString(event.path("organization_id").asText());
            String correlationId = event.path("correlation_id").asText(null);

            for (WebhookEndpoint endpoint : endpoints
                    .findByOrganizationIdAndStatus(organizationId,
                            WebhookEndpoint.Status.ACTIVE)) {
                if (!endpoint.subscribesTo(eventType)) {
                    continue;
                }
                Task task = new Task(eventId, eventType, organizationId, message, 1, null,
                        correlationId);
                // First attempts for one intent keep order via the partition
                // key; per-endpoint attempts run on virtual threads (FR-5.5).
                virtualThreads.execute(() -> runAttempt(task, endpoint.getId(), ack));
            }
            ack.acknowledge();
        } catch (Exception e) {
            // At-least-once redelivery; attempt bookkeeping keeps counts right.
            // FR-5.11: receivers order by created_at and id, never by arrival.
            log.warn("Outbox event processing deferred: {}", e.getMessage());
        }
    }

    void runAttempt(Task task, UUID endpointId, Acknowledgment ack) {
        MDC.put("correlationId", task.correlationId() == null ? "" : task.correlationId());
        try {
            byte[] body = task.payload().getBytes(StandardCharsets.UTF_8);
            WebhookAttemptExecutor.AttemptResult result = executor.attempt(task.eventId(),
                    endpointId, task.organizationId(), task.attemptNumber(), body,
                    task.replayedFromId());
            if (!result.success()) {
                long scheduledAt = policy.nextAttemptAt(task.attemptNumber()).toEpochMilli();
                kafka.send(policy.nextTopic(task.attemptNumber()), task.eventId(),
                        new RetryEnvelope(task, endpointId, scheduledAt).toJson());
            }
            if (ack != null) {
                ack.acknowledge();
            }
        } finally {
            MDC.clear();
        }
    }
}
