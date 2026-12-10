package com.payflow.outbox;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Routes a failed delivery attempt (FR-5.7). The envelope published to the
 * next retry topic carries attempt + 1, so the consumer executes and logs the
 * next attempt with the right number and the chain walks 1 -> 2 -> 3 -> 4 -> 5
 * -> DLQ instead of looping on attempt 1.
 */
@Component
public class WebhookRetryRouter {

    private final WebhookRetryPolicy policy;
    private final KafkaTemplate<String, String> kafka;

    public WebhookRetryRouter(WebhookRetryPolicy policy, KafkaTemplate<String, String> kafka) {
        this.policy = policy;
        this.kafka = kafka;
    }

    /**
     * After attempt N failed: attempt N + 1 is scheduled on the topic for N
     * (1m, 5m, 30m, 2h); after the fifth failure the task goes to the DLQ.
     * Returns the topic used, for logging and tests.
     */
    public String afterFailure(WebhookDeliveryListener.Task failed, UUID endpointId) {
        WebhookDeliveryListener.Task next = failed.nextAttempt();
        String topic;
        RetryEnvelope envelope;
        if (next.attemptNumber() > WebhookRetryPolicy.MAX_ATTEMPTS) {
            topic = WebhookRetryPolicy.TOPIC_DLQ;
            envelope = new RetryEnvelope(failed, endpointId, 0);
        } else {
            topic = policy.nextTopic(failed.attemptNumber());
            envelope = new RetryEnvelope(next, endpointId,
                    policy.nextAttemptAt(failed.attemptNumber()).toEpochMilli());
        }
        kafka.send(topic, failed.eventId(), envelope.toJson());
        return topic;
    }

    /** Poison pill on a retry topic: no task can be rebuilt, so dead-letter the raw record. */
    public void deadLetterRaw(String message) {
        kafka.send(WebhookRetryPolicy.TOPIC_DLQ, "malformed", message);
    }
}
