package com.payflow.outbox;

import com.payflow.common.chaos.ChaosGuard;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * FR-5.7 retry schedule: 5 attempts total, waits 1m, 5m, 30m, 2h after
 * each failure (cumulative T+0, T+1m, T+6m, T+36m, T+156m). While chaos
 * is enabled the waits divide by 60 (FR-7.7).
 */
@Component
public class WebhookRetryPolicy {

    public static final String TOPIC_RETRY_1M = "payflow.webhooks.retry.1m";
    public static final String TOPIC_RETRY_5M = "payflow.webhooks.retry.5m";
    public static final String TOPIC_RETRY_30M = "payflow.webhooks.retry.30m";
    public static final String TOPIC_RETRY_2H = "payflow.webhooks.retry.2h";
    public static final String TOPIC_DLQ = "payflow.webhooks.dlq";
    public static final String TOPIC_REPLAY = "payflow.webhooks.replay";

    private final List<Long> waitsSeconds;
    private final List<Long> chaosWaitsSeconds;
    private final ChaosGuard chaosGuard;

    public WebhookRetryPolicy(
            @Value("${payflow.webhooks.retry-waits-seconds:60,300,1800,7200}") List<Long> waitsSeconds,
            @Value("${payflow.webhooks.chaos-retry-waits-seconds:1,5,30,120}") List<Long> chaosWaitsSeconds,
            ChaosGuard chaosGuard) {
        this.waitsSeconds = waitsSeconds;
        this.chaosWaitsSeconds = chaosWaitsSeconds;
        this.chaosGuard = chaosGuard;
    }

    public static final int MAX_ATTEMPTS = 5;

    /** Wait in seconds after failure number `failureCount` (1-based). */
    public long waitSeconds(int failureCount) {
        List<Long> schedule = chaosGuard.isEnabled() ? chaosWaitsSeconds : waitsSeconds;
        int index = Math.min(Math.max(failureCount, 1), schedule.size()) - 1;
        return schedule.get(index);
    }

    public String nextTopic(int attemptNumber) {
        return switch (attemptNumber) {
            case 1 -> TOPIC_RETRY_1M;
            case 2 -> TOPIC_RETRY_5M;
            case 3 -> TOPIC_RETRY_30M;
            case 4 -> TOPIC_RETRY_2H;
            default -> TOPIC_DLQ;
        };
    }

    public Instant nextAttemptAt(int failureCount) {
        return Instant.now().plusSeconds(waitSeconds(failureCount));
    }
}
