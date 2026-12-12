package com.payflow.outbox.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.common.web.PageCursor;
import com.payflow.outbox.OutboxEvent;
import com.payflow.outbox.OutboxEventRepository;
import com.payflow.outbox.RetryEnvelope;
import com.payflow.outbox.WebhookDeliveryLog;
import com.payflow.outbox.WebhookDeliveryLogRepository;
import com.payflow.outbox.WebhookRetryPolicy;
import com.payflow.security.UserAuthentication;
import com.payflow.tenancy.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FR-5.9 / FR-7.6: the delivery log inspector filters, keyset-paginates,
 * hides secrets while exposing attempt diagnostics, and the manual replay
 * starts a fresh attempt-1 chain through the Kafka replay topic without
 * moving money (FR-5.9, PRD 3.2 row 6).
 */
class WebhookDeliveriesControllerTest {

    private static final UUID ORG = UUID.randomUUID();

    private final WebhookDeliveryLogRepository logs = mock(WebhookDeliveryLogRepository.class);
    private final OutboxEventRepository outbox = mock(OutboxEventRepository.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final WebhookDeliveriesController controller =
            new WebhookDeliveriesController(logs, outbox, kafka);

    @BeforeEach
    void signInAsDeveloper() {
        SecurityContextHolder.getContext().setAuthentication(
                new UserAuthentication(UUID.randomUUID(), ORG, Role.DEVELOPER));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static WebhookDeliveryLog delivery(Integer durationMs, Instant nextAttemptAt,
                                               UUID replayedFromId, String requestHeaders) {
        return new WebhookDeliveryLog("evt-" + UUID.randomUUID(), "payment_intent.succeeded",
                UUID.randomUUID(), UUID.randomUUID(), ORG, 2,
                WebhookDeliveryLog.Status.RETRY_SCHEDULED, 500, "connect timeout",
                durationMs, requestHeaders, nextAttemptAt, replayedFromId);
    }

    @Test
    void listReturnsBriefRowsAndNullCursorForAPartialPage() {
        WebhookDeliveryLog row = delivery(120, Instant.now().plusSeconds(30), null,
                "{\"content-type\":\"application/json\"}");
        when(logs.pageForOrg(eq(ORG), isNull(), isNull(), isNull(), isNull(), isNull(),
                eq(PageRequest.of(0, 50)))).thenReturn(List.of(row));

        Map<String, Object> body = controller.list(null, null, null, 50, null);

        assertThat(body).containsEntry("next_cursor", null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        assertThat(items).hasSize(1);
        Map<String, Object> brief = items.get(0);
        assertThat(brief)
                .containsEntry("id", row.getId().toString())
                .containsEntry("event_id", row.getEventId())
                .containsEntry("event_type", row.getEventType())
                .containsEntry("endpoint_id", row.getEndpointId().toString())
                .containsEntry("chain_id", row.getChainId().toString())
                .containsEntry("attempt_number", 2)
                .containsEntry("status", "RETRY_SCHEDULED")
                .containsEntry("http_status", 500)
                .containsEntry("error", "connect timeout")
                .containsEntry("duration_ms", 120)
                .containsEntry("replayed_from_id", null);
    }

    @Test
    void listClampsTheLimitAndParsesEveryFilterAndCursor() {
        Instant cursorAt = Instant.parse("2026-12-12T00:00:00Z");
        UUID cursorId = UUID.randomUUID();
        UUID endpointId = UUID.randomUUID();
        String cursor = PageCursor.encode(cursorAt, cursorId);
        when(logs.pageForOrg(eq(ORG), eq(WebhookDeliveryLog.Status.RETRY_SCHEDULED),
                eq("payment_intent.succeeded"), eq(endpointId), eq(cursorAt), eq(cursorId),
                eq(PageRequest.of(0, 200)))).thenReturn(List.of(delivery(1, null, null, null)));

        Map<String, Object> body = controller.list("RETRY_SCHEDULED", "payment_intent.succeeded",
                endpointId, 500, cursor);

        assertThat(body).containsEntry("next_cursor", null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        assertThat(items).hasSize(1);
    }

    @Test
    void listBuildsTheNextCursorWhenThePageIsFull() {
        WebhookDeliveryLog first = delivery(1, null, null, null);
        WebhookDeliveryLog last = delivery(null, null, UUID.randomUUID(), null);
        when(logs.pageForOrg(eq(ORG), isNull(), isNull(), isNull(), isNull(), isNull(),
                eq(PageRequest.of(0, 2)))).thenReturn(List.of(first, last));

        Map<String, Object> body = controller.list(null, null, null, 2, null);

        assertThat(body.get("next_cursor"))
                .isEqualTo(PageCursor.encode(last.getCreatedAt(), last.getId()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        assertThat(items.get(0)).containsEntry("duration_ms", 1);
        assertThat(items.get(1))
                .containsEntry("duration_ms", 0)
                .containsEntry("replayed_from_id", last.getReplayedFromId().toString());
    }

    @Test
    void detailExposesHeadersAndOutboxPayloadWithoutSecrets() {
        WebhookDeliveryLog row = delivery(80, Instant.parse("2026-12-12T01:00:00Z"), null,
                "{\"content-type\":\"application/json\",\"x-signature\":\"sig\"}");
        when(logs.findByIdAndOrganizationId(row.getId(), ORG)).thenReturn(Optional.of(row));
        OutboxEvent source = new OutboxEvent(UUID.randomUUID(), "payment_intent.succeeded",
                "{\"correlation_id\":\"corr-9\",\"amount\":5000}", "corr-9");
        when(outbox.findByEventId(row.getEventId())).thenReturn(Optional.of(source));

        Map<String, Object> body = controller.detail(row.getId());

        assertThat(body).containsEntry("next_attempt_at", "2026-12-12T01:00:00Z");
        assertThat(body.get("request_headers")).isEqualTo(Map.of(
                "content-type", "application/json", "x-signature", "sig"));
        assertThat(body.get("payload")).isEqualTo(Map.of(
                "correlation_id", "corr-9", "amount", 5000));
    }

    @Test
    void detailToleratesNullHeadersAndAMissingOutboxRow() {
        WebhookDeliveryLog row = delivery(null, null, null, null);
        when(logs.findByIdAndOrganizationId(row.getId(), ORG)).thenReturn(Optional.of(row));
        when(outbox.findByEventId(row.getEventId())).thenReturn(Optional.empty());

        Map<String, Object> body = controller.detail(row.getId());

        assertThat(body)
                .containsEntry("next_attempt_at", null)
                .containsEntry("request_headers", null)
                .containsEntry("payload", null)
                .containsEntry("duration_ms", 0);
    }

    @Test
    void detailToleratesCorruptHeaderJson() {
        WebhookDeliveryLog row = delivery(5, null, null, "{corrupt-json");
        when(logs.findByIdAndOrganizationId(row.getId(), ORG)).thenReturn(Optional.of(row));
        when(outbox.findByEventId(row.getEventId())).thenReturn(Optional.empty());

        Map<String, Object> body = controller.detail(row.getId());

        assertThat(body).containsEntry("request_headers", null);
    }

    @Test
    void detailOfALogFromAnotherOrganizationIsNotFound() {
        when(logs.findByIdAndOrganizationId(any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.detail(UUID.randomUUID()))
                .isInstanceOf(ApiProblemException.class);
    }

    @Test
    void retryPublishesAReplayEnvelopeAndReturns202() {
        WebhookDeliveryLog row = delivery(120, null, null, "{}");
        when(logs.findByIdAndOrganizationId(row.getId(), ORG)).thenReturn(Optional.of(row));
        OutboxEvent source = new OutboxEvent(UUID.randomUUID(), "payment_intent.succeeded",
                "{\"correlation_id\":\"corr-42\"}", "corr-42");
        when(outbox.findByEventId(row.getEventId())).thenReturn(Optional.of(source));

        ResponseEntity<Map<String, Object>> response = controller.retry(row.getId());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).containsKeys("new_chain_id", "replayed_from_id",
                "scheduled_at");
        assertThat(response.getBody().get("replayed_from_id")).isEqualTo(row.getId().toString());

        ArgumentCaptor<String> envelopeJson = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq(WebhookRetryPolicy.TOPIC_REPLAY), eq(row.getEventId()),
                envelopeJson.capture());
        RetryEnvelope envelope = RetryEnvelope.fromJson(envelopeJson.getValue());
        assertThat(envelope.task().eventId()).isEqualTo(row.getEventId());
        assertThat(envelope.task().eventType()).isEqualTo(row.getEventType());
        assertThat(envelope.task().organizationId()).isEqualTo(ORG);
        assertThat(envelope.task().payload()).isEqualTo(source.getPayload());
        assertThat(envelope.task().attemptNumber()).isEqualTo(1);
        assertThat(envelope.task().replayedFromId()).isEqualTo(row.getId());
        assertThat(envelope.task().correlationId()).isEqualTo("corr-42");
        assertThat(envelope.task().chainId()).isNotEqualTo(row.getChainId());
        assertThat(envelope.endpointId()).isEqualTo(row.getEndpointId());
    }

    @Test
    void retryWithoutAnOutboxRowIsNotFound() {
        WebhookDeliveryLog row = delivery(1, null, null, "{}");
        when(logs.findByIdAndOrganizationId(row.getId(), ORG)).thenReturn(Optional.of(row));
        when(outbox.findByEventId(row.getEventId())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.retry(row.getId()))
                .isInstanceOf(ApiProblemException.class)
                .extracting(e -> ((ApiProblemException) e).code())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void retryWithACorruptOutboxPayloadFailsLoudly() {
        WebhookDeliveryLog row = delivery(1, null, null, "{}");
        when(logs.findByIdAndOrganizationId(row.getId(), ORG)).thenReturn(Optional.of(row));
        OutboxEvent corrupt = new OutboxEvent(UUID.randomUUID(), "payment_intent.succeeded",
                "{not-json", "corr");
        when(outbox.findByEventId(row.getEventId())).thenReturn(Optional.of(corrupt));

        assertThatThrownBy(() -> controller.retry(row.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Corrupt outbox payload");
    }
}
