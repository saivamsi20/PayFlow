package com.payflow.integration;

import com.payflow.ledger.LedgerEntryRepository;
import com.payflow.ledger.WalletRepository;
import com.payflow.ledger.WithdrawalService;
import com.payflow.payment.PaymentIntentService;
import com.payflow.tenancy.ApiKeyService;
import com.payflow.tenancy.AuthService;
import com.payflow.tenancy.OnboardingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Story 1 and FR-4.3/4.4 over real HTTP: first create 201, duplicate
 * replays byte-for-byte with Idempotent-Replayed, different payload 422,
 * missing key 400; cross-tenant reads 404.
 */
class IdempotencyHttpIT extends IntegrationTestBase {

    @Autowired TestRestTemplate rest;
    @Autowired OnboardingService onboarding;
    @Autowired ApiKeyService apiKeys;
    @Autowired PaymentIntentService payments;
    @Autowired WalletRepository wallets;
    @Autowired LedgerEntryRepository ledger;
    @Autowired WithdrawalService withdrawalService;
    @Autowired AuthService authService;

    private record Org(UUID id, String secretKey) {
    }

    private Org onboardWithKey(String name, String email) {
        var created = onboarding.onboard(name, email, "merchant-password-12", null);
        var key = apiKeys.create(created.organizationId(), com.payflow.tenancy.ApiKey.Type.SECRET);
        return new Org(created.organizationId(), key.fullKey());
    }

    private HttpHeaders auth(String secretKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(secretKey);
        return headers;
    }

    @Test
    void duplicateCreateReplaysCachedResponse() {
        Org org = onboardWithKey("Acme Idem", "acme-idem@example.com");
        String key = "idem-http-" + UUID.randomUUID().toString().substring(0, 20);
        String body = "{\"amount\":100000,\"currency\":\"INR\"}";
        // FR-4.1: the key rides in the header; without it the filter answers
        // 400 IDEMPOTENCY_KEY_REQUIRED before the controller runs.
        HttpHeaders headers = auth(org.secretKey);
        headers.set("Idempotency-Key", key);

        ResponseEntity<String> first = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
        assertThat(first.getStatusCode().value()).isEqualTo(201);
        assertThat(first.getHeaders().getFirst("Idempotent-Replayed")).isNull();

        ResponseEntity<String> duplicate = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
        assertThat(duplicate.getStatusCode().value()).isEqualTo(201);
        assertThat(duplicate.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(duplicate.getBody()).isEqualTo(first.getBody());

        // different payload with the same key -> 422 IDEMPOTENCY_KEY_REUSED
        ResponseEntity<String> reused = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":250000,\"currency\":\"INR\"}", headers),
                String.class);
        assertThat(reused.getStatusCode().value()).isEqualTo(422);
        assertThat(reused.getBody()).contains("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void missingKeyIsRejectedWith400() {
        Org org = onboardWithKey("Acme NoKey", "acme-nokey@example.com");
        HttpHeaders headers = auth(org.secretKey); // no Idempotency-Key
        ResponseEntity<String> response = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":100000,\"currency\":\"INR\"}", headers),
                String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).contains("IDEMPOTENCY_KEY_REQUIRED");
    }

    @Test
    void duplicateCaptureReplaysCached200() {
        Org org = onboardWithKey("Acme CapReplay", "acme-capreplay@example.com");
        String idem = "idem-cap-" + UUID.randomUUID().toString().substring(0, 20);
        HttpHeaders headers = auth(org.secretKey);
        headers.set("Idempotency-Key", idem);
        ResponseEntity<String> created = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":100000,\"currency\":\"INR\"}", headers),
                String.class);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        String intentId = com.payflow.common.json.Json.read(created.getBody(), Map.class)
                .get("id").toString();

        String authorizeKey = "idem-auth-" + UUID.randomUUID().toString().substring(0, 20);
        HttpHeaders authHeaders = auth(org.secretKey);
        authHeaders.set("Idempotency-Key", authorizeKey);
        ResponseEntity<String> authorized = rest.exchange(
                "/v1/payment-intents/" + intentId + "/authorize", HttpMethod.POST,
                // SNAKE_CASE wire contract (PRD 7.6): the field is payment_method_token
                new HttpEntity<>("{\"payment_method_token\":\"pm_test_approve\"}", authHeaders),
                String.class);
        assertThat(authorized.getStatusCode().value()).isEqualTo(200);

        String captureKey = "idem-capture-" + UUID.randomUUID().toString().substring(0, 20);
        HttpHeaders captureHeaders = auth(org.secretKey);
        captureHeaders.set("Idempotency-Key", captureKey);
        ResponseEntity<String> captured = rest.exchange(
                "/v1/payment-intents/" + intentId + "/capture", HttpMethod.POST,
                new HttpEntity<>("{}", captureHeaders), String.class);
        assertThat(captured.getStatusCode().value()).isEqualTo(200);

        ResponseEntity<String> capturedAgain = rest.exchange(
                "/v1/payment-intents/" + intentId + "/capture", HttpMethod.POST,
                new HttpEntity<>("{}", captureHeaders), String.class);
        assertThat(capturedAgain.getStatusCode().value()).isEqualTo(200);
        assertThat(capturedAgain.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(capturedAgain.getBody()).isEqualTo(captured.getBody());
    }

    @Test
    void crossTenantReadsReturn404() {
        Org orgA = onboardWithKey("Acme TenA", "acme-tena@example.com");
        Org orgB = onboardWithKey("Acme TenB", "acme-tenb@example.com");
        String key = "idem-ten-" + UUID.randomUUID().toString().substring(0, 20);
        HttpHeaders headers = auth(orgA.secretKey);
        headers.set("Idempotency-Key", key);
        ResponseEntity<String> created = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":100000,\"currency\":\"INR\"}", headers),
                String.class);
        String intentId = com.payflow.common.json.Json.read(created.getBody(), Map.class)
                .get("id").toString();

        // Org B must not be able to read Org A's intent (FR-1.10: 404, never 403)
        ResponseEntity<String> foreign = rest.exchange(
                "/v1/payment-intents/" + intentId, HttpMethod.GET,
                new HttpEntity<>(null, auth(orgB.secretKey)), String.class);
        assertThat(foreign.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void declinedAuthorizationReturns402AndCommitsFailed() {
        Org org = onboardWithKey("Acme Decline", "acme-decline@example.com");
        HttpHeaders headers = auth(org.secretKey);
        headers.set("Idempotency-Key", "idem-dec-" + UUID.randomUUID().toString().substring(0, 20));
        ResponseEntity<String> created = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":100000,\"currency\":\"INR\"}", headers),
                String.class);
        String intentId = com.payflow.common.json.Json.read(created.getBody(), Map.class)
                .get("id").toString();

        HttpHeaders declineHeaders = auth(org.secretKey);
        declineHeaders.set("Idempotency-Key",
                "idem-dec2-" + UUID.randomUUID().toString().substring(0, 20));
        ResponseEntity<String> declined = rest.exchange(
                "/v1/payment-intents/" + intentId + "/authorize", HttpMethod.POST,
                // SNAKE_CASE wire contract (PRD 7.6): the field is payment_method_token
                new HttpEntity<>("{\"payment_method_token\":\"pm_test_decline\"}", declineHeaders),
                String.class);
        assertThat(declined.getStatusCode().value()).isEqualTo(402);
        assertThat(declined.getBody()).contains("PAYMENT_DECLINED");

        ResponseEntity<String> detail = rest.exchange(
                "/v1/payment-intents/" + intentId, HttpMethod.GET,
                new HttpEntity<>(null, auth(org.secretKey)), String.class);
        assertThat(detail.getBody()).contains("FAILED");
    }

    @Test
    void loginThenRefreshRotationRevokesFamilyOnReuse() {
        var created = onboarding.onboard("Acme Auth", "acme-auth@example.com",
                "merchant-password-12", null);
        var login = authService.login("acme-auth@example.com", "merchant-password-12");
        assertThat(login.accessToken()).isNotBlank();

        // rotation works
        var refreshed = authService.refresh(login.refreshToken());
        assertThat(refreshed.refreshToken()).isNotEqualTo(login.refreshToken());

        // reuse of the rotated token revokes the whole family (FR-1.5)
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> authService.refresh(login.refreshToken()))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class)
                .hasMessageContaining("family revoked");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> authService.refresh(refreshed.refreshToken()))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class)
                .hasMessageContaining("family revoked");
    }
}
