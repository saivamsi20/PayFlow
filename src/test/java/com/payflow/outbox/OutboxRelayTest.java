package com.payflow.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FR-5.4 / decision D8: SKIP LOCKED selection, publish and PUBLISHED mark
 * share one relay transaction; the broker ack precedes the mark and a
 * broker failure leaves the unacked rows PENDING.
 */
class OutboxRelayTest {

    private final OutboxEventRepository repository = mock(OutboxEventRepository.class);
    private final PlatformTransactionManager transactionManager =
            mock(PlatformTransactionManager.class);

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(repository.countByStatus(any())).thenReturn(0L);
        when(repository.findFirstByStatusOrderByCreatedAtAsc(any())).thenReturn(Optional.empty());
    }

    private static OutboxEvent pending() {
        return new OutboxEvent(UUID.randomUUID(), "payment_intent.created",
                "{\"id\":\"evt_" + UUID.randomUUID() + "\"}", "corr");
    }

    @Test
    void selectionRunsInsideTheRelayTransactionBeforeAnythingIsPublished() {
        when(repository.lockPending(anyInt())).thenReturn(List.of());
        OutboxRelay relay = new OutboxRelay(repository,
                (topic, key, payload, correlationId) -> CompletableFuture.completedFuture(null),
                transactionManager, new SimpleMeterRegistry());

        relay.drainOnce(null);

        InOrder order = inOrder(transactionManager, repository);
        order.verify(transactionManager).getTransaction(any());
        order.verify(repository).lockPending(OutboxRelay.BATCH);
        order.verify(transactionManager).commit(any());
    }

    @Test
    void publishesThenMarksTheManagedRowPublishedInsideTheSameTransaction() {
        OutboxEvent event = pending();
        when(repository.lockPending(anyInt())).thenReturn(List.of(event));
        List<String[]> sent = new ArrayList<>();
        OutboxRelay relay = new OutboxRelay(repository, (topic, key, payload, correlationId) -> {
            sent.add(new String[]{topic, key, payload});
            return CompletableFuture.completedFuture(null);
        }, transactionManager, new SimpleMeterRegistry());

        relay.drainOnce(null);

        assertThat(sent).hasSize(1);
        assertThat(sent.get(0)[0]).isEqualTo(OutboxRelay.OUTBOX_TOPIC);
        assertThat(sent.get(0)[1]).isEqualTo(event.getAggregateId().toString());
        assertThat(sent.get(0)[2]).isEqualTo(event.getPayload());
        assertThat(event.getStatus()).isEqualTo(OutboxEvent.Status.PUBLISHED);
        assertThat(event.getPublishedAt()).isNotNull();
        assertThat(relay.isHealthy()).isTrue();
    }

    @Test
    void brokerFailureKeepsTheRowPendingAndReportsUnhealthy() {
        OutboxEvent event = pending();
        when(repository.lockPending(anyInt())).thenReturn(List.of(event));
        OutboxRelay relay = new OutboxRelay(repository,
                (topic, key, payload, correlationId) -> CompletableFuture.failedFuture(new RuntimeException("broker down")),
                transactionManager, new SimpleMeterRegistry());

        relay.drainOnce(null);

        assertThat(event.getStatus()).isEqualTo(OutboxEvent.Status.PENDING);
        assertThat(event.getPublishedAt()).isNull();
        assertThat(relay.isHealthy()).isFalse();
    }

    @Test
    void aMidBatchBrokerFailureMarksOnlyTheAckedPrefix() {
        OutboxEvent acked = pending();
        OutboxEvent notAcked = pending();
        when(repository.lockPending(anyInt())).thenReturn(List.of(acked, notAcked));
        OutboxRelay relay = new OutboxRelay(repository, (topic, key, payload, correlationId) -> {
            if (key.equals(notAcked.getAggregateId().toString())) {
                return CompletableFuture.failedFuture(new RuntimeException("broker down"));
            }
            return CompletableFuture.completedFuture(null);
        }, transactionManager, new SimpleMeterRegistry());

        relay.drainOnce(null);

        assertThat(acked.getStatus()).isEqualTo(OutboxEvent.Status.PUBLISHED);
        assertThat(notAcked.getStatus()).isEqualTo(OutboxEvent.Status.PENDING);
        assertThat(relay.isHealthy()).isFalse();
    }

    @Test
    void recoverAfterAFailureSetsHealthBackToUp() {
        OutboxEvent event = pending();
        when(repository.lockPending(anyInt())).thenReturn(List.of(event), List.of());
        OutboxRelay relay = new OutboxRelay(repository,
                (topic, key, payload, correlationId) -> CompletableFuture.failedFuture(new RuntimeException("down")),
                transactionManager, new SimpleMeterRegistry());
        relay.drainOnce(null);
        assertThat(relay.isHealthy()).isFalse();

        relay.drainOnce(null);   // nothing pending anymore: the next poll reports healthy

        assertThat(relay.isHealthy()).isTrue();
    }
}
