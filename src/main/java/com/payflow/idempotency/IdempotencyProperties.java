package com.payflow.idempotency;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** FR-4.2 TTLs. */
@ConfigurationProperties(prefix = "payflow.idempotency")
public record IdempotencyProperties(Duration completedTtl, Duration inProgressTtl) {

    public IdempotencyProperties {
        if (completedTtl == null) {
            completedTtl = Duration.ofHours(24);
        }
        if (inProgressTtl == null) {
            inProgressTtl = Duration.ofSeconds(30);
        }
    }
}
