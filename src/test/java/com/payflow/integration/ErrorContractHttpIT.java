package com.payflow.integration;

import com.payflow.security.JwtService;
import com.payflow.tenancy.OnboardingService;
import com.payflow.tenancy.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRD 7.6 over real HTTP: rejections raised before the DispatcherServlet
 * (authentication, idempotency key, rate limit) and by method security are
 * RFC 7807 problem+json with the right status, never the container's 500.
 */
class ErrorContractHttpIT extends IntegrationTestBase {

    @Autowired TestRestTemplate rest;
    @Autowired OnboardingService onboarding;
    @Autowired UserRepository users;
    @Autowired JwtService jwt;
    @Autowired com.payflow.tenancy.ApiKeyService apiKeys;
    @Autowired com.payflow.tenancy.AuthService authService;

    private static void assertProblem(ResponseEntity<String> response, int status, String code) {
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .as("content type %s", response.getHeaders().getContentType()).isTrue();
        assertThat(response.getHeaders().getFirst("X-Correlation-ID")).isNotBlank();
        assertThat(response.getBody())
                .contains("\"code\":\"" + code + "\"")
                .contains("\"correlation_id\":")
                .contains("\"type\":\"https://payflow.dev/problems/")
                .contains("\"status\":" + status);
    }

    @Test
    void missingCredentialIs401ProblemJson() {
        ResponseEntity<String> response = rest.exchange("/v1/payment-intents", HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), String.class);
        assertProblem(response, 401, "UNAUTHENTICATED");
        assertThat(response.getHeaders().getFirst("WWW-Authenticate")).isEqualTo("Bearer");
    }

    @Test
    void unknownApiKeyIs401ProblemJson() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth("sk_test_" + "Z".repeat(32));
        ResponseEntity<String> response = rest.exchange("/v1/payment-intents", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertProblem(response, 401, "UNAUTHENTICATED");
    }

    @Test
    void analyticsRejectsApiKeysAndAllowsUserJwt() {
        var organizationId = onboarding.onboard("Acme Analytics", "acme-analytics@example.com",
                "merchant-password-12", null).organizationId();
        var publishableKey = apiKeys.create(organizationId,
                com.payflow.tenancy.ApiKey.Type.PUBLISHABLE).fullKey();

        HttpHeaders keyHeaders = new HttpHeaders();
        keyHeaders.setBearerAuth(publishableKey);
        ResponseEntity<String> keyResponse = rest.exchange("/v1/analytics/overview",
                HttpMethod.GET, new HttpEntity<>(keyHeaders), String.class);
        assertProblem(keyResponse, 403, "FORBIDDEN");

        var user = users.findByEmailIgnoreCase("acme-analytics@example.com").orElseThrow();
        HttpHeaders userHeaders = new HttpHeaders();
        userHeaders.setBearerAuth(jwt.issue(user.getId(), organizationId, "MERCHANT_ADMIN"));
        ResponseEntity<String> userResponse = rest.exchange("/v1/analytics/overview",
                HttpMethod.GET, new HttpEntity<>(userHeaders), String.class);
        assertThat(userResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(userResponse.getBody()).contains("\"latest_reconciliation\"");
    }

    @Test
    void malformedJsonBodyIs400ProblemJson() {
        var created = onboarding.onboard("Acme BadJson", "acme-badjson@example.com",
                "merchant-password-12", null);
        var secretKey = apiKeys.create(created.organizationId(),
                com.payflow.tenancy.ApiKey.Type.SECRET).fullKey();
        // Authentication runs before the DispatcherServlet (PRD 7.6), so an
        // unauthenticated request gets 401 before any body parsing. A valid
        // credential is required to reach the malformed-body rejection.
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(secretKey);
        headers.set("Idempotency-Key", "idem-badjson-" + UUID.randomUUID().toString().substring(0, 20));
        ResponseEntity<String> response = rest.exchange("/v1/payment-intents", HttpMethod.POST,
                new HttpEntity<>("{\"amount\": 100000, ", headers), String.class);
        assertProblem(response, 400, "VALIDATION_FAILED");
    }

    // PRD 3.2: DEVELOPER may capture payments, so an unknown intent surfaces
    // the 404 NOT_FOUND problem+json contract through the JWT auth path.
    @Test
    void developerJwtCaptureOnUnknownIntentIs404ProblemJson() {
        var created = onboarding.onboard("Acme Dev403", "acme-dev403@example.com",
                "merchant-password-12", null);
        var user = users.findByEmailIgnoreCase("acme-dev403@example.com").orElseThrow();
        String developerToken = jwt.issue(user.getId(), created.organizationId(), "DEVELOPER");

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(developerToken);
        headers.set("Idempotency-Key", "idem-dev403-" + UUID.randomUUID().toString().substring(0, 20));
        ResponseEntity<String> response = rest.exchange(
                "/v1/payment-intents/" + UUID.randomUUID() + "/capture", HttpMethod.POST,
                new HttpEntity<>("{}", headers), String.class);
        assertProblem(response, 404, "NOT_FOUND");
    }

    @Test
    void unknownIntentIs404ProblemJsonNot500() {
        var created = onboarding.onboard("Acme NotFound", "acme-notfound@example.com",
                "merchant-password-12", null).organizationId();
        var key = apiKeys.create(created, com.payflow.tenancy.ApiKey.Type.SECRET).fullKey();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(key);
        ResponseEntity<String> response = rest.exchange(
                "/v1/payment-intents/" + UUID.randomUUID(), HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertProblem(response, 404, "NOT_FOUND");
    }

    // PRD 3.2 matrix: every denied case has a test.

    @Test
    void publishableKeyCannotCapture() {
        var created = onboarding.onboard("Acme Pk403", "acme-pk403@example.com",
                "merchant-password-12", null).organizationId();
        var key = apiKeys.create(created, com.payflow.tenancy.ApiKey.Type.PUBLISHABLE).fullKey();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(key);
        // FR-4.1: the IdempotencyFilter rejects any mutating request without a
        // valid key (400) before method security gets to answer 403.
        headers.set("Idempotency-Key", "idem-pk403-" + UUID.randomUUID().toString().substring(0, 20));
        ResponseEntity<String> response = rest.exchange(
                "/v1/payment-intents/" + UUID.randomUUID() + "/capture", HttpMethod.POST,
                new HttpEntity<>("{}", headers), String.class);
        assertProblem(response, 403, "FORBIDDEN");
    }

    @Test
    void developerCannotSettle() {
        var created = onboarding.onboard("Acme DevSettle", "acme-devsettle@example.com",
                "merchant-password-12", null);
        var user = users.findByEmailIgnoreCase("acme-devsettle@example.com").orElseThrow();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwt.issue(user.getId(), created.organizationId(), "DEVELOPER"));
        // FR-4.1: without a valid Idempotency-Key the filter answers 400
        // before method security can deny the DEVELOPER role with 403.
        headers.set("Idempotency-Key", "idem-devset-" + UUID.randomUUID().toString().substring(0, 20));
        ResponseEntity<String> response = rest.exchange(
                "/v1/payment-intents/" + UUID.randomUUID() + "/settle", HttpMethod.POST,
                new HttpEntity<>("{}", headers), String.class);
        assertProblem(response, 403, "FORBIDDEN");
    }

    @Test
    void platformAdminCannotCaptureButCanReadApiKeys() {
        var login = authService.login("admin@payflow.test", "bootstrap-admin-password");
        HttpHeaders captureHeaders = new HttpHeaders();
        captureHeaders.setBearerAuth(login.accessToken());
        // FR-4.1: a missing Idempotency-Key is a 400 from the filter and
        // would mask the PLATFORM_ADMIN capture denial (403, PRD 3.2).
        captureHeaders.set("Idempotency-Key",
                "idem-pa403-" + UUID.randomUUID().toString().substring(0, 20));
        ResponseEntity<String> capture = rest.exchange(
                "/v1/payment-intents/" + UUID.randomUUID() + "/capture", HttpMethod.POST,
                new HttpEntity<>("{}", captureHeaders), String.class);
        assertProblem(capture, 403, "FORBIDDEN");

        HttpHeaders listHeaders = new HttpHeaders();
        listHeaders.setBearerAuth(login.accessToken());
        ResponseEntity<String> keys = rest.exchange("/v1/api-keys", HttpMethod.GET,
                new HttpEntity<>(listHeaders), String.class);
        assertThat(keys.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void developerCannotViewWalletLedger() {
        var created = onboarding.onboard("Acme DevLedger", "acme-devledger@example.com",
                "merchant-password-12", null);
        var user = users.findByEmailIgnoreCase("acme-devledger@example.com").orElseThrow();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(jwt.issue(user.getId(), created.organizationId(), "DEVELOPER"));
        ResponseEntity<String> response = rest.exchange(
                "/v1/wallets/" + UUID.randomUUID() + "/ledger", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertProblem(response, 403, "FORBIDDEN");
    }
}
