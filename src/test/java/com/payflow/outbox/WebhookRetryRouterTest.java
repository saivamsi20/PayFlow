package com.payflow.outbox;

import com.payflow.common.chaos.ChaosGuard;
import com.payflow.common.chaos.ChaosProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * FR-5.7: the retry chain advances the attempt number 1 -> 2 -> 3 -> 4 -> 5
 * and reaches the DLQ; it never replays attempt 1 forever.
 */
class WebhookRetryRouterTest {

    private final UUID endpointId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final WebhookRetryPolicy normalPolicy = new WebhookRetryPolicy(
            List.of(60L, 300L, 1800L, 7200L), List.of(1L, 5L, 30L, 120L),
            new ChaosGuard(new ChaosProperties(false)));

    private WebhookDeliveryListener.Task task(int attempt) {
        return new WebhookDeliveryListener.Task("evt_abc", "payment_intent.captured",
                organizationId, "{\"id\":\"evt_abc\"}", UUID.randomUUID(), attempt, null,
                "corr-12345678");
    }

    @Test
    void nextAttemptCopiesTheDeliveryAndIncrementsTheNumber() {
        WebhookDeliveryListener.Task first = new WebhookDeliveryListener.Task("evt_abc",
                "payment_intent.captured", organizationId, "{}", UUID.randomUUID(), 1,
                UUID.randomUUID(), "corr");
        WebhookDeliveryListener.Task next = first.nextAttempt();
        assertThat(next.attemptNumber()).isEqualTo(2);
        assertThat(next.eventId()).isEqualTo(first.eventId());
        assertThat(next.eventType()).isEqualTo(first.eventType());
        assertThat(next.organizationId()).isEqualTo(first.organizationId());
        assertThat(next.payload()).isEqualTo(first.payload());
        assertThat(next.replayedFromId()).isEqualTo(first.replayedFromId());
        assertThat(next.correlationId()).isEqualTo(first.correlationId());
    }

    @Test
    void failedAttemptOneSchedulesAttemptTwoOnTheOneMinuteTopic() {
        WebhookRetryRouter router = new WebhookRetryRouter(normalPolicy, kafka);
        long before = System.currentTimeMillis();

        String topic = router.afterFailure(task(1), endpointId);

        assertThat(topic).isEqualTo(WebhookRetryPolicy.TOPIC_RETRY_1M);
        RetryEnvelope envelope = capturedEnvelope(WebhookRetryPolicy.TOPIC_RETRY_1M);
        assertThat(envelope.task().attemptNumber()).isEqualTo(2);
        assertThat(envelope.task().eventId()).isEqualTo("evt_abc");
        assertThat(envelope.endpointId()).isEqualTo(endpointId);
        assertThat(envelope.scheduledAt()).isBetween(before + 59_000L,
                System.currentTimeMillis() + 61_000L);
    }

    @Test
    void attemptsWalkThroughEveryRetryTopicWithIncreasingNumbers() {
        WebhookRetryRouter router = new WebhookRetryRouter(normalPolicy, kafka);
        assertThat(router.afterFailure(task(2), endpointId)).isEqualTo(WebhookRetryPolicy.TOPIC_RETRY_5M);
        assertThat(capturedEnvelope(WebhookRetryPolicy.TOPIC_RETRY_5M).task().attemptNumber()).isEqualTo(3);
        assertThat(router.afterFailure(task(3), endpointId)).isEqualTo(WebhookRetryPolicy.TOPIC_RETRY_30M);
        assertThat(capturedEnvelope(WebhookRetryPolicy.TOPIC_RETRY_30M).task().attemptNumber()).isEqualTo(4);
        assertThat(router.afterFailure(task(4), endpointId)).isEqualTo(WebhookRetryPolicy.TOPIC_RETRY_2H);
        assertThat(capturedEnvelope(WebhookRetryPolicy.TOPIC_RETRY_2H).task().attemptNumber()).isEqualTo(5);
    }

    @Test
    void fifthFailureGoesToTheDlqInsteadOfSchedulingASixthAttempt() {
        WebhookRetryRouter router = new WebhookRetryRouter(normalPolicy, kafka);

        String topic = router.afterFailure(task(5), endpointId);

        assertThat(topic).isEqualTo(WebhookRetryPolicy.TOPIC_DLQ);
        RetryEnvelope envelope = capturedEnvelope(WebhookRetryPolicy.TOPIC_DLQ);
        assertThat(envelope.task().attemptNumber()).isEqualTo(5);   // the failed attempt, for inspection
        assertThat(envelope.scheduledAt()).isZero();
    }

    @Test
    void chaosScheduleAppliesWhenChaosIsEnabled() {
        WebhookRetryPolicy chaosPolicy = new WebhookRetryPolicy(
                List.of(60L, 300L, 1800L, 7200L), List.of(1L, 5L, 30L, 120L),
                new ChaosGuard(new ChaosProperties(true)));
        WebhookRetryRouter router = new WebhookRetryRouter(chaosPolicy, kafka);
        long before = System.currentTimeMillis();

        router.afterFailure(task(1), endpointId);

        RetryEnvelope envelope = capturedEnvelope(WebhookRetryPolicy.TOPIC_RETRY_1M);
        assertThat(envelope.scheduledAt()).isBetween(before, System.currentTimeMillis() + 2_000L);
    }

    private RetryEnvelope capturedEnvelope(String topic) {
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq(topic), eq("evt_abc"), payload.capture());
        return RetryEnvelope.fromJson(payload.getValue());
    }
}
