package com.payflow.outbox;

import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Appends outbox rows inside the caller's transaction (FR-5.3). Event
 * bodies hold id (evt_ + UUID), type, created_at, organization_id and
 * data (FR-5.2).
 */
@Service
public class OutboxService {

    public static final String PAYMENT_INTENT_CREATED = "payment_intent.created";
    public static final String PAYMENT_INTENT_AUTHORIZED = "payment_intent.authorized";
    public static final String PAYMENT_INTENT_CAPTURED = "payment_intent.captured";
    public static final String PAYMENT_INTENT_SETTLED = "payment_intent.settled";
    public static final String PAYMENT_INTENT_REFUNDED = "payment_intent.refunded";
    public static final String PAYMENT_INTENT_FAILED = "payment_intent.failed";
    public static final String WALLET_WITHDRAWAL_COMPLETED = "wallet.withdrawal.completed";

    private final OutboxEventRepository outbox;

    public OutboxService(OutboxEventRepository outbox) {
        this.outbox = outbox;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent append(String eventType, UUID aggregateId, UUID organizationId,
                              Object dataSnapshot) {
        String eventId = "evt_" + UUID.randomUUID();
        String payload = """
                {"id":"%s","type":"%s","created_at":"%s","organization_id":"%s","data":%s}
                """.formatted(eventId, eventType, java.time.Instant.now(),
                organizationId, dataSnapshot);
        OutboxEvent event = new OutboxEvent(aggregateId, eventType, payload,
                MDC.get("correlationId"));
        return outbox.save(event);
    }

    public String eventIdOf(OutboxEvent event) {
        // extract the evt_ id from the payload for delivery logging. jsonb
        // normalises whitespace on the way back from PostgreSQL, so parse
        // the JSON instead of searching for a literal "id":" fragment.
        try {
            String id = com.payflow.common.json.Json.mapper().readTree(event.getPayload())
                    .path("id").asText(null);
            return id != null ? id : event.getId().toString();
        } catch (Exception e) {
            return event.getId().toString();
        }
    }
}
