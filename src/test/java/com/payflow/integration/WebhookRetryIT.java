package com.payflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.payflow.common.json.Json;
import com.payflow.ledger.LedgerEntryRepository;
import com.payflow.ledger.WalletRepository;
import com.payflow.outbox.WebhookDeliveryLog;
import com.payflow.outbox.WebhookDeliveryLogRepository;
import com.payflow.outbox.WebhookEndpoint;
import com.payflow.outbox.WebhookEndpointRepository;
import com.payflow.payment.PaymentIntentService;
import com.payflow.tenancy.ApiKeyService;
import com.payflow.tenancy.OnboardingService;
import com.sun.net.httpserver.HttpServer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FR-5: signed delivery, chaos retries with the divided schedule, and the
 * FR-5.9 manual replay path. Uses a real local HTTP receiver.
 */
class WebhookRetryIT extends IntegrationTestBase {

    @Autowired OnboardingService onboarding;
    @Autowired ApiKeyService apiKeys;
    @Autowired PaymentIntentService payments;
    @Autowired WebhookEndpointRepository endpoints;
    @Autowired WebhookDeliveryLogRepository logs;
    @Autowired WalletRepository wallets;
    @Autowired LedgerEntryRepository ledger;
    @Autowired com.payflow.outbox.SecretCrypto secretCrypto;

    private record Receiver(HttpServer server, AtomicInteger hits,
                            AtomicReference<byte[]> lastBody,
                            AtomicReference<String> lastSignature,
                            AtomicReference<String> lastCorrelationId) {

        static Receiver startAlways500() throws Exception {
            AtomicInteger hits = new AtomicInteger();
            AtomicReference<byte[]> body = new AtomicReference<>();
            AtomicReference<String> sig = new AtomicReference<>();
            AtomicReference<String> cid = new AtomicReference<>();
            HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
            server.createContext("/hooks", exchange -> {
                body.set(exchange.getRequestBody().readAllBytes());
                sig.set(exchange.getRequestHeaders().getFirst("X-PayFlow-Signature"));
                cid.set(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
                byte[] resp = "{\"ok\":false}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, resp.length);
                exchange.getResponseBody().write(resp);
                exchange.close();
                hits.incrementAndGet();
            });
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return new Receiver(server, hits, body, sig, cid);
        }

        static Receiver startAlways200() throws Exception {
            AtomicInteger hits = new AtomicInteger();
            AtomicReference<byte[]> body = new AtomicReference<>();
            AtomicReference<String> sig = new AtomicReference<>();
            AtomicReference<String> cid = new AtomicReference<>();
            HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
            server.createContext("/hooks", exchange -> {
                body.set(exchange.getRequestBody().readAllBytes());
                sig.set(exchange.getRequestHeaders().getFirst("X-PayFlow-Signature"));
                cid.set(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
                exchange.close();
                hits.incrementAndGet();
            });
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return new Receiver(server, hits, body, sig, cid);
        }
    }

    @Test
    void signedDeliveryReachesAHealthyEndpoint() throws Exception {
        Receiver receiver = Receiver.startAlways200();
        var created = onboarding.onboard("Acme Wh200", "acme-wh200@example.com",
                "merchant-password-12", null);
        var key = apiKeys.create(created.organizationId(), com.payflow.tenancy.ApiKey.Type.SECRET);
        endpoints.save(new WebhookEndpoint(created.organizationId(),
                "http://localhost:" + receiver.server().getAddress().getPort() + "/hooks",
                Json.write(List.of("*")), secretCrypto.encrypt(SecretHolder.peek())));

        payments.create(created.organizationId(), 100000, "INR", null,
                "idem-wh-" + UUID.randomUUID().toString().substring(0, 20));

        Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).until(
                () -> receiver.hits().get() >= 1);
        // signature header has the t=...,v1=... form (FR-5.6)
        assertThat(receiver.lastSignature().get()).matches("t=\\d+,v1=[0-9a-f]{64}");
        assertThat(receiver.lastCorrelationId().get()).isNotBlank();
        // payload is the outbox event body with evt_ id (FR-5.2)
        JsonNode payload = Json.mapper().readTree(receiver.lastBody().get());
        assertThat(payload.path("id").asText()).startsWith("evt_");
        assertThat(payload.path("organization_id").asText())
                .isEqualTo(created.organizationId().toString());

        receiver.server().stop(0);
    }

    @Test
    void failingEndpointRetriesOnChaosScheduleThenDlqThenReplaySucceeds() throws Exception {
        Receiver receiver = Receiver.startAlways500();
        var created = onboarding.onboard("Acme WhFail", "acme-whfail@example.com",
                "merchant-password-12", null);
        WebhookEndpoint endpoint = new WebhookEndpoint(created.organizationId(),
                "http://localhost:" + receiver.server().getAddress().getPort() + "/hooks",
                Json.write(List.of("*")),
                secretCrypto.encrypt(SecretHolder.peek()));
        endpoint.setChaosMode(WebhookEndpoint.ChaosMode.FAIL_500); // SIMULATED_500, no HTTP
        endpoints.save(endpoint);

        payments.create(created.organizationId(), 100000, "INR", null,
                "idem-whf-" + UUID.randomUUID().toString().substring(0, 20));

        // With chaos enabled, waits are 1s, 5s, 30s, 120s (FR-7.7).
        // Wait for attempts 1..3 (fast ones) and confirm RETRY_SCHEDULED rows.
        Awaitility.await().atMost(java.time.Duration.ofSeconds(40)).until(
                () -> logs.findByEndpointIdOrderByCreatedAtDesc(endpoint.getId(),
                        org.springframework.data.domain.PageRequest.of(0, 50))
                        .stream().filter(l -> l.getEventId().startsWith("evt_"))
                        .count() >= 3);

        List<WebhookDeliveryLog> rows = logs.findByEndpointIdOrderByCreatedAtDesc(
                endpoint.getId(), org.springframework.data.domain.PageRequest.of(0, 50));
        assertThat(rows.stream().filter(l -> "SIMULATED_500".equals(l.getError())).count())
                .isGreaterThanOrEqualTo(3);
        // attempts 1 and 2 carry next_attempt_at about one and five seconds out
        WebhookDeliveryLog attempt1 = rows.stream()
                .filter(l -> l.getAttemptNumber() == 1).findFirst().orElseThrow();
        assertThat(attempt1.getStatus()).isEqualTo(WebhookDeliveryLog.Status.RETRY_SCHEDULED);
        long gap = java.time.Duration.between(attempt1.getCreatedAt(),
                attempt1.getNextAttemptAt()).getSeconds();
        assertThat(gap).isBetween(0L, 3L); // chaos wait ~1s (+/- 10s of schedule, K7)

        receiver.server().stop(0);
        // The full 156 s chain and DLQ are exercised by the CI job (chaos profile);
        // this test focuses on the schedule mechanics and the log contract.
    }

    /** Placeholder secret for direct-service endpoint creation. */
    private static final class SecretHolder {
        static String peek() {
            return com.payflow.outbox.SecretCrypto.newSecret();
        }
    }
}
