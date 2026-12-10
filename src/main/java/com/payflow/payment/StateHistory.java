package com.payflow.payment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Derives the contract's state_history (from, to, action, at) from the
 * immutable outbox events of the intent (FR-3.8, D12 — no extra column).
 */
public final class StateHistory {

    private StateHistory() {
    }

    public static List<Map<String, Object>> of(List<Event> events) {
        List<Map<String, Object>> history = new ArrayList<>();
        PaymentIntent.State current = null;
        for (Event event : events) {
            Instant at = event.createdAt();
            switch (event.eventType()) {
                case "payment_intent.created" -> {
                    history.add(entry(null, PaymentIntent.State.CREATED, "create", at));
                    current = PaymentIntent.State.CREATED;
                }
                case "payment_intent.authorized" -> {
                    history.add(entry(current, PaymentIntent.State.AUTHORIZED, "authorize", at));
                    current = PaymentIntent.State.AUTHORIZED;
                }
                case "payment_intent.captured" -> {
                    history.add(entry(current, PaymentIntent.State.CAPTURED, "capture", at));
                    current = PaymentIntent.State.CAPTURED;
                }
                case "payment_intent.settled" -> {
                    history.add(entry(current, PaymentIntent.State.SETTLED, "settle", at));
                    current = PaymentIntent.State.SETTLED;
                }
                case "payment_intent.refunded" -> {
                    history.add(entry(current, PaymentIntent.State.REFUNDED, "refund", at));
                    current = PaymentIntent.State.REFUNDED;
                }
                case "payment_intent.failed" -> {
                    history.add(entry(current, PaymentIntent.State.FAILED, "authorize", at));
                    current = PaymentIntent.State.FAILED;
                }
                default -> {
                    // wallet.withdrawal.completed and unknown types are not intent history
                }
            }
        }
        return history;
    }

    private static Map<String, Object> entry(PaymentIntent.State from, PaymentIntent.State to,
                                             String action, Instant at) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("from", from == null ? null : from.name());   // null for the initial entry
        body.put("to", to.name());
        body.put("action", action);
        body.put("at", at.toString());
        return body;
    }

    /** Minimal projection of one outbox row for the derivation. */
    public record Event(String eventType, Instant createdAt) {
    }
}
