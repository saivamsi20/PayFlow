package com.payflow.outbox;

import com.payflow.common.json.Json;

import java.util.UUID;

/**
 * Wrapper message carried on the retry topics (FR-5.7): the original
 * delivery task plus the endpoint and the epoch-milli time the next
 * attempt becomes due.
 */
public record RetryEnvelope(WebhookDeliveryListener.Task task, UUID endpointId,
                            long scheduledAt) {

    public String toJson() {
        return Json.write(this);
    }

    public static RetryEnvelope fromJson(String json) {
        return Json.read(json, RetryEnvelope.class);
    }
}
