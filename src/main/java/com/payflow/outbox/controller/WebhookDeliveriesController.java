package com.payflow.outbox.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.payflow.common.error.ApiProblemException;
import com.payflow.common.json.Json;
import com.payflow.outbox.OutboxEvent;
import com.payflow.outbox.OutboxEventRepository;
import com.payflow.outbox.RetryEnvelope;
import com.payflow.outbox.WebhookDeliveryListener;
import com.payflow.outbox.WebhookDeliveryLog;
import com.payflow.outbox.WebhookDeliveryLogRepository;
import com.payflow.outbox.WebhookRetryPolicy;
import com.payflow.tenancy.CurrentUser;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Webhook log inspector and manual replay (FR-5.9, FR-7.6). */
@RestController
@RequestMapping("/v1/webhook-deliveries")
@PreAuthorize("hasAnyRole('MERCHANT_ADMIN','DEVELOPER')")
public class WebhookDeliveriesController {

    private final WebhookDeliveryLogRepository logs;
    private final OutboxEventRepository outbox;
    private final KafkaTemplate<String, String> kafka;

    public WebhookDeliveriesController(WebhookDeliveryLogRepository logs,
                                       OutboxEventRepository outbox,
                                       KafkaTemplate<String, String> kafka) {
        this.logs = logs;
        this.outbox = outbox;
        this.kafka = kafka;
    }

    @GetMapping
    public List<Map<String, Object>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String event_type,
            @RequestParam(required = false) UUID endpoint_id,
            @RequestParam(defaultValue = "50") int limit) {
        WebhookDeliveryLog.Status parsed = status == null
                ? null : WebhookDeliveryLog.Status.valueOf(status);
        Pageable page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        return logs.search(CurrentUser.organizationId(), parsed, event_type, endpoint_id, page)
                .stream()
                .<Map<String, Object>>map(this::brief)
                .toList();
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable UUID id) {
        WebhookDeliveryLog log = load(id);
        Map<String, Object> body = new HashMap<>(brief(log));
        body.put("nextAttemptAt", log.getNextAttemptAt() == null
                ? "" : log.getNextAttemptAt().toString());
        return body;
    }

    /**
     * FR-5.9: starts a new delivery chain with attempt 1 within 5 s, the
     * same event payload (sourced from the immutable outbox row), a fresh
     * signature timestamp, and replayed_from_id set. No Idempotency-Key —
     * it moves no money and receivers deduplicate on the event id.
     */
    @PostMapping("/{id}/replay")
    public ResponseEntity<Map<String, Object>> replay(@PathVariable UUID id) {
        WebhookDeliveryLog log = load(id);
        OutboxEvent source = outbox.findByEventId(log.getEventId())
                .orElseThrow(() -> new ApiProblemException(
                        com.payflow.common.error.ErrorCode.NOT_FOUND,
                        "Event payload not found for replay"));
        JsonNode payload;
        try {
            payload = Json.mapper().readTree(source.getPayload());
        } catch (Exception e) {
            throw new IllegalStateException("Corrupt outbox payload", e);
        }
        WebhookDeliveryListener.Task task = new WebhookDeliveryListener.Task(
                log.getEventId(),
                source.getEventType(),
                log.getOrganizationId(),
                source.getPayload(),
                1,
                log.getId(),
                payload.path("correlation_id").asText(""));
        RetryEnvelope envelope = new RetryEnvelope(task, log.getEndpointId(),
                Instant.now().toEpochMilli());
        kafka.send(WebhookRetryPolicy.TOPIC_REPLAY, log.getEventId(), envelope.toJson());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "replayedFromId", log.getId().toString(),
                "endpointId", log.getEndpointId().toString(),
                "status", "REPLAY_STARTED"));
    }

    private WebhookDeliveryLog load(UUID id) {
        WebhookDeliveryLog log = logs.findById(id)
                .orElseThrow(ApiProblemException::notFound);
        if (!log.getOrganizationId().equals(CurrentUser.organizationId())) {
            throw ApiProblemException.notFound();
        }
        return log;
    }

    private Map<String, Object> brief(WebhookDeliveryLog log) {
        return Map.of(
                "id", log.getId().toString(),
                "eventId", log.getEventId(),
                "endpointId", log.getEndpointId().toString(),
                "attemptNumber", log.getAttemptNumber(),
                "status", log.getStatus().name(),
                "httpStatus", log.getHttpStatus() == null ? 0 : log.getHttpStatus(),
                "error", log.getError() == null ? "" : log.getError(),
                "durationMs", log.getDurationMs() == null ? 0 : log.getDurationMs(),
                "replayedFromId", log.getReplayedFromId() == null
                        ? "" : log.getReplayedFromId().toString(),
                "createdAt", log.getCreatedAt().toString());
    }
}
