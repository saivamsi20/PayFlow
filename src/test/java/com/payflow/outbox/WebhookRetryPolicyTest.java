package com.payflow.outbox;

import com.payflow.common.chaos.ChaosGuard;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** FR-5.7 schedule and FR-7.7 chaos division; K7 timing basis. */
class WebhookRetryPolicyTest {

    private final ChaosGuard chaosOff = new ChaosGuard(new com.payflow.common.chaos.ChaosProperties(false));
    private final ChaosGuard chaosOn = new ChaosGuard(new com.payflow.common.chaos.ChaosProperties(true));

    @Test
    void normalScheduleIs1m5m30m2h() {
        WebhookRetryPolicy policy = new WebhookRetryPolicy(
                List.of(60L, 300L, 1800L, 7200L), List.of(1L, 5L, 30L, 120L), chaosOff);
        assertThat(policy.waitSeconds(1)).isEqualTo(60);
        assertThat(policy.waitSeconds(2)).isEqualTo(300);
        assertThat(policy.waitSeconds(3)).isEqualTo(1800);
        assertThat(policy.waitSeconds(4)).isEqualTo(7200);
    }

    @Test
    void cumulativeTimesAreT0_1m_6m_36m_156m() {
        WebhookRetryPolicy policy = new WebhookRetryPolicy(
                List.of(60L, 300L, 1800L, 7200L), List.of(1L, 5L, 30L, 120L), chaosOff);
        long t = 0;
        assertThat(t).isZero();
        t += policy.waitSeconds(1);
        assertThat(t).isEqualTo(60);
        t += policy.waitSeconds(2);
        assertThat(t).isEqualTo(360);
        t += policy.waitSeconds(3);
        assertThat(t).isEqualTo(2160);
        t += policy.waitSeconds(4);
        assertThat(t).isEqualTo(9360); // 156 minutes in seconds
    }

    @Test
    void chaosScheduleDividesBySixty() {
        WebhookRetryPolicy policy = new WebhookRetryPolicy(
                List.of(60L, 300L, 1800L, 7200L), List.of(1L, 5L, 30L, 120L), chaosOn);
        long t = 0;
        for (int failure = 1; failure <= 4; failure++) {
            t += policy.waitSeconds(failure);
        }
        assertThat(t).isEqualTo(156);
    }

    @Test
    void topicProgressionEndsAtDlq() {
        WebhookRetryPolicy policy = new WebhookRetryPolicy(
                List.of(60L, 300L, 1800L, 7200L), List.of(1L, 5L, 30L, 120L), chaosOff);
        assertThat(policy.nextTopic(1)).isEqualTo("payflow.webhooks.retry.1m");
        assertThat(policy.nextTopic(2)).isEqualTo("payflow.webhooks.retry.5m");
        assertThat(policy.nextTopic(3)).isEqualTo("payflow.webhooks.retry.30m");
        assertThat(policy.nextTopic(4)).isEqualTo("payflow.webhooks.retry.2h");
        assertThat(policy.nextTopic(5)).isEqualTo("payflow.webhooks.dlq");
        assertThat(WebhookRetryPolicy.MAX_ATTEMPTS).isEqualTo(5);
    }
}
