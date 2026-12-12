package com.payflow.outbox;

import com.payflow.common.chaos.ChaosGuard;
import com.payflow.common.json.Json;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import okhttp3.Dns;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Executes a single webhook delivery attempt (FR-5.5): HTTP POST outside
 * any database transaction, 5-second timeout, no redirect follow, one
 * WebhookDeliveryLog row per attempt with the headers that were sent
 * (never the secret). FR-7.8: chaos_mode=FAIL_500 is honored only while
 * chaos is enabled; otherwise the endpoint is called normally.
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
    private final ChaosGuard chaosGuard;
    private final OkHttpClient client;
    private final MeterRegistry meters;
    private final Duration attemptTimeout;

    public WebhookAttemptExecutor(WebhookEndpointRepository endpoints, SecretCrypto crypto,
                                  WebhookSignature signature, SsrfGuard ssrfGuard,
                                  WebhookDeliveryLogRepository logs, WebhookRetryPolicy policy,
                                  ChaosGuard chaosGuard, MeterRegistry meters,
                                  @Value("${payflow.webhooks.attempt-timeout-ms:5000}") long timeoutMs) {
        this.endpoints = endpoints;
        this.crypto = crypto;
        this.signature = signature;
        this.ssrfGuard = ssrfGuard;
        this.logs = logs;
        this.policy = policy;
        this.chaosGuard = chaosGuard;
        this.meters = meters;
        this.attemptTimeout = Duration.ofMillis(timeoutMs);   // FR-5.5: 5 s request timeout
        this.client = new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(false)
                .followSslRedirects(false)
                .proxy(Proxy.NO_PROXY)
                .build();
    }

    /**
     * Runs one attempt and commits its log row. Success means HTTP 2xx
     * within the timeout; non-2xx, timeout, connection error and redirects
     * are failures.
     */
    public AttemptResult attempt(String eventId, String eventType, UUID chainId,
                                 UUID endpointId, UUID organizationId, int attemptNumber,
                                 byte[] body, UUID replayedFromId) {
        WebhookEndpoint endpoint = endpoints.findById(endpointId)
                .orElseThrow(() -> new IllegalStateException("Endpoint vanished"));

        long start = System.nanoTime();
        boolean success;
        Integer httpStatus = null;
        String error = null;
        Map<String, String> sentHeaders = new LinkedHashMap<>();
        sentHeaders.put("Content-Type", "application/json");

        boolean simulateFailure = endpoint.getChaosMode() == WebhookEndpoint.ChaosMode.FAIL_500
                && chaosGuard.isEnabled();   // FR-7.8: chaos only in chaos-enabled environments

        if (simulateFailure) {
            // FR-7.7: record a simulated 500 instead of calling the merchant
            error = "SIMULATED_500";
            success = false;
        } else {
            try {
                URI target = URI.create(endpoint.getUrl());
                String host = target.getHost();
                if (host != null && host.startsWith("[") && host.endsWith("]")) {
                    host = host.substring(1, host.length() - 1);
                }
                List<InetAddress> approvedAddresses = ssrfGuard.resolvePublic(endpoint.getUrl());
                String secret = crypto.decrypt(endpoint.getSecretEncrypted());
                String header = signature.sign(secret, body);
                sentHeaders.put(WebhookSignature.HEADER, header);
                String correlationId = MDC.get("correlationId") == null
                        ? "" : MDC.get("correlationId");
                sentHeaders.put("X-Correlation-ID", correlationId);
                OkHttpClient pinnedClient = client.newBuilder()
                        .callTimeout(attemptTimeout)
                        .dns(pinnedDns(host, approvedAddresses))
                        .build();
                Request request = new Request.Builder()
                        .url(endpoint.getUrl())
                        .header("Content-Type", "application/json")
                        .header(WebhookSignature.HEADER, header)
                        .header("X-Correlation-ID", correlationId)
                        .post(RequestBody.create(body, MediaType.get("application/json")))
                        .build();
                try (Response response = pinnedClient.newCall(request).execute()) {
                    httpStatus = response.code();
                    if (response.code() >= 200 && response.code() < 300) {
                        success = true;
                    } else if (response.code() >= 300 && response.code() < 400) {
                        error = "REDIRECT";
                        success = false;
                    } else if (response.code() >= 500) {
                        error = "HTTP_5XX";
                        success = false;
                    } else {
                        error = "HTTP_4XX";
                        success = false;
                    }
                }
            } catch (InterruptedIOException e) {
                error = "TIMEOUT";
                success = false;
            } catch (IOException e) {
                error = "CONNECTION_ERROR";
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
        logs.save(new WebhookDeliveryLog(eventId, eventType, chainId, endpointId,
                organizationId, attemptNumber, status, httpStatus, error, durationMs,
                Json.write(sentHeaders), nextAttemptAt, replayedFromId));
        meters.counter("payflow_webhook_deliveries_total", "status", status.name()).increment();
        if (status == WebhookDeliveryLog.Status.DEAD_LETTERED) {
            meters.counter("payflow_webhook_dlq_total").increment();
            log.error("Webhook delivery dead-lettered: eventId={} endpointId={} error={}",
                    eventId, endpointId, error);
        }
        return new AttemptResult(success, httpStatus, error, durationMs);
    }

    static Dns pinnedDns(String hostname, List<InetAddress> addresses) {
        return requestedHost -> {
            if (hostname == null || !hostname.equalsIgnoreCase(requestedHost)) {
                throw new UnknownHostException("Unapproved webhook host: " + requestedHost);
            }
            return addresses;
        };
    }
}
