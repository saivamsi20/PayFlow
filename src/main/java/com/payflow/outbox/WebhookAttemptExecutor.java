package com.payflow.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Executes a single webhook delivery attempt (FR-5.5): HTTP POST outside
 * any database transaction, 5-second timeout, no redirect follow, one
 * WebhookDeliveryLog row per attempt.
 */
@Component
public class WebhookAttemptExecutor {

    public record AttemptResult(boolean success, Integer httpStatus, String error,
                                int durationMs) {
    }

    private static final Logger log = LoggerFactory.getLogger(WebhookAttemptExecutor.class);

    private final WebhookEndpointRepository endpoints;
    private final SecretCrypto crypto;
    private final WebhookSignature signature;
    private final SsrfGuard ssrfGuard;
    private final WebhookDeliveryLogRepository logs;
    private final WebhookRetryPolicy policy;
    private final HttpClient client;
    private final MeterRegistry meters;

    public WebhookAttemptExecutor(WebhookEndpointRepository endpoints, SecretCrypto crypto,
                                  WebhookSignature signature, SsrfGuard ssrfGuard,
                                  WebhookDeliveryLogRepository logs, WebhookRetryPolicy policy,
                                  MeterRegistry meters,
                                  @Value("${payflow.webhooks.attempt-timeout-ms:5000}") long timeoutMs) {
        this.endpoints = endpoints;
        this.crypto = crypto;
        this.signature = signature;
        this.ssrfGuard = ssrfGuard;
        this.logs = logs;
        this.policy = policy;
        this.meters = meters;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Runs one attempt and commits its log row. Success means HTTP 2xx
     * within the timeout; non-2xx, timeout, connection error and redirects
     * are failures.
     */
    public AttemptResult attempt(String eventId, UUID endpointId, UUID organizationId,
                                 int attemptNumber, byte[] body, UUID replayedFromId) {
        WebhookEndpoint endpoint = endpoints.findById(endpointId)
                .orElseThrow(() -> new IllegalStateException("Endpoint vanished"));

        long start = System.nanoTime();
        boolean success;
        Integer httpStatus = null;
        String error = null;

        if (endpoint.getChaosMode() == WebhookEndpoint.ChaosMode.FAIL_500) {
            // FR-7.7: record a simulated 500 instead of calling the merchant
            error = "SIMULATED_500";
            success = false;
        } else {
            try {
                ssrfGuard.requirePublic(endpoint.getUrl());
                String secret = crypto.decrypt(endpoint.getSecretEncrypted());
                String header = signature.sign(secret, body);
                HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint.getUrl()))
                        .timeout(Duration.ofMillis(5000))
                        .header("Content-Type", "application/json")
                        .header(WebhookSignature.HEADER, header)
                        .header("X-Correlation-ID",
                                MDC.get("correlationId") == null ? "" : MDC.get("correlationId"))
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                        .build();
                HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
                httpStatus = response.statusCode();
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    success = true;
                } else if (response.statusCode() >= 300 && response.statusCode() < 400) {
                    error = "REDIRECT";
                    success = false;
                } else if (response.statusCode() >= 500) {
                    error = "HTTP_5XX";
                    success = false;
                } else {
                    error = "HTTP_4XX";
                    success = false;
                }
            } catch (java.net.http.HttpTimeoutException e) {
                error = "TIMEOUT";
                success = false;
            } catch (IllegalStateException e) {
                error = "CONNECTION_ERROR";
                success = false;
            } catch (Exception e) {
                error = "CONNECTION_ERROR";
                success = false;
            }
        }
        int durationMs = (int) Math.max(0, (System.nanoTime() - start) / 1_000_000);

        WebhookDeliveryLog.Status status;
        Instant nextAttemptAt = null;
        if (success) {
            status = WebhookDeliveryLog.Status.SUCCEEDED;
        } else if (attemptNumber < WebhookRetryPolicy.MAX_ATTEMPTS) {
            status = WebhookDeliveryLog.Status.RETRY_SCHEDULED;
            nextAttemptAt = Instant.now().plusSeconds(policy.waitSeconds(attemptNumber));
        } else {
            status = WebhookDeliveryLog.Status.DEAD_LETTERED;
        }
        logs.save(new WebhookDeliveryLog(eventId, endpointId, organizationId, attemptNumber,
                status, httpStatus, error, durationMs, nextAttemptAt, replayedFromId));
        meters.counter("payflow_webhook_deliveries_total", "status", status.name()).increment();
        if (status == WebhookDeliveryLog.Status.DEAD_LETTERED) {
            meters.counter("payflow_webhook_dlq_total").increment();
            log.error("Webhook delivery dead-lettered: eventId={} endpointId={} error={}",
                    eventId, endpointId, error);
        }
        return new AttemptResult(success, httpStatus, error, durationMs);
    }
}
