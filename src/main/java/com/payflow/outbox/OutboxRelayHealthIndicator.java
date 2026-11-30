package com.payflow.outbox;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/** outbox_relay health indicator (FR-5.10, PRD 7.5). */
@Component("outbox_relay")
public class OutboxRelayHealthIndicator implements HealthIndicator {

    private final OutboxRelay relay;

    public OutboxRelayHealthIndicator(OutboxRelay relay) {
        this.relay = relay;
    }

    @Override
    public Health health() {
        return relay.isHealthy() ? Health.up().build() : Health.down().build();
    }
}
