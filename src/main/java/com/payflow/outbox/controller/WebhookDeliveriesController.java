package com.payflow.outbox.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.common.json.Json;
import com.payflow.common.web.PageCursor;
import com.payflow.outbox.OutboxEvent;
import com.payflow.outbox.OutboxEventRepository;
import com.payflow.outbox.RetryEnvelope;
import com.payflow.outbox.WebhookDeliveryListener;
import com.payflow.outbox.WebhookDeliveryLog;
import com.payflow.outbox.WebhookDeliveryLogRepository;
import com.payflow.outbox.WebhookEndpointRepository;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Webhook log inspector and manual replay (FR-5.9, FR-7.6). Paths per the
 * OpenAPI contract: /v1/webhooks/deliveries[/{id}[/retry]].
 */
@RestController
@RequestMapping("/v1/webhooks/deliveries")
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
    public Map<String, Object> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String event_type,
            @RequestParam(required = false) UUID endpoint_id,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor) {
        WebhookDeliveryLog.Status parsed = status == null
                ? null : WebhookDeliveryLog.Status.valueOf(status);
        Pageable page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        UUID org = CurrentUser.organizationId();
        List<WebhookDeliveryLog> rows = logs.pageForOrg(org, parsed, event_type, endpoint_id,
                c == null ? null : c.createdAt(), c == null ? null : c.id(), page);

        List<Map<String, Object>> items = rows.stream().map(WebhookDeliveriesController::brief)
                .toList();
        String next = null;
        if (rows.size() == Math.min(Math.max(limit, 1), 200)) {
            WebhookDeliveryLog last = rows.get(rows.size() - 1);
            next = PageCursor.encode(last.getCreatedAt(), last.getId());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable UUID id) {
        WebhookDeliveryLog log = load(id);
        Map<String, Object> body = new LinkedHashMap<>(brief(log));
        body.put("next_attempt_at", log.getNextAttemptAt() == null
                ? null : log.getNextAttemptAt().toString());
        // request headers sent on this attempt, secrets never included (FR-5.6)
        body.put("request_headers", readObject(log.getRequestHeaders()));
        body.put("payload", readObject(payloadOf(log.getEventId())));
        return body;
    }

    /**
     * FR-5.9: starts a new delivery chain with attempt 1 within 5 s, the
     * same event payload (sourced from the immutable outbox row), a fresh
     * signature timestamp, and replayed_from_id set. No Idempotency-Key —
     * it moves no money and receivers deduplicate on the event id.
     */
    @PostMapping("/{id}/retry")
    public ResponseEntity<Map<String, Object>> retry(@PathVariable UUID id) {
        WebhookDeliveryLog log = load(id);
        OutboxEvent source = outbox.findByEventId(log.getEventId())
                .orElseThrow(() -> new ApiProblemException(ErrorCode.NOT_FOUND,
                        "Event payload not found for replay"));
        JsonNode payload;
        try {
            payload = Json.mapper().readTree(source.getPayload());
        } catch (Exception e) {
            throw new IllegalStateException("Corrupt outbox payload", e);
        }
        UUID newChainId = UUID.randomUUID();
        WebhookDeliveryListener.Task task = new WebhookDeliveryListener.Task(
                log.getEventId(),
                log.getEventType(),
                log.getOrganizationId(),
                source.getPayload(),
                newChainId,
                1,
                log.getId(),
                payload.path("correlation_id").asText(""));
        RetryEnvelope envelope = new RetryEnvelope(task, log.getEndpointId(),
                Instant.now().toEpochMilli());
        kafka.send(WebhookRetryPolicy.TOPIC_REPLAY, log.getEventId(), envelope.toJson());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "new_chain_id", newChainId.toString(),
                "replayed_from_id", log.getId().toString(),
                "scheduled_at", Instant.now().toString()));
    }

    private WebhookDeliveryLog load(UUID id) {
        WebhookDeliveryLog log = logs.findByIdAndOrganizationId(id, CurrentUser.organizationId())
                .orElseThrow(ApiProblemException::notFound);
        return log;
    }

    private String payloadOf(String eventId) {
        return outbox.findByEventId(eventId).map(OutboxEvent::getPayload).orElse(null);
    }

    private static Object readObject(String json) {
        if (json == null) {
            return null;
        }
        try {
            return Json.mapper().readValue(json, Object.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, Object> brief(WebhookDeliveryLog log) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", log.getId().toString());
        body.put("event_id", log.getEventId());
        body.put("event_type", log.getEventType());
        body.put("endpoint_id", log.getEndpointId().toString());
        body.put("chain_id", log.getChainId().toString());
        body.put("attempt_number", log.getAttemptNumber());
        body.put("status", log.getStatus().name());
        body.put("http_status", log.getHttpStatus());
        body.put("error", log.getError());
        body.put("duration_ms", log.getDurationMs() == null ? 0 : log.getDurationMs());
        body.put("next_attempt_at", log.getNextAttemptAt() == null
                ? null : log.getNextAttemptAt().toString());
        body.put("replayed_from_id", log.getReplayedFromId() == null
                ? null : log.getReplayedFromId().toString());
        body.put("created_at", log.getCreatedAt().toString());
        return body;
    }
}
