package com.payflow.common.error;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRD 7.6 error contract: application/problem+json with type, title, status,
 * detail, instance, code and correlation_id, in the same shape whether it is
 * written by the controller advice or straight from a filter.
 */
class ProblemResponseWriterTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ProblemResponseWriter writer = new ProblemResponseWriter(mapper);

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void writesTheOpenApiProblemShapeForAFilterRejection() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MDC.put("correlationId", "corr-12345678");

        writer.write(request, response, new ApiProblemException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED,
                "Idempotency-Key must be 16-64 characters from A-Z a-z 0-9 _ -"));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getHeader("X-Correlation-ID")).isEqualTo("corr-12345678");
        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("type").asText())
                .isEqualTo("https://payflow.dev/problems/idempotency-key-required");
        assertThat(body.path("title").asText()).isEqualTo("Missing or malformed Idempotency-Key");
        assertThat(body.path("status").asInt()).isEqualTo(400);
        assertThat(body.path("detail").asText()).startsWith("Idempotency-Key must be");
        assertThat(body.path("instance").asText()).isEqualTo("/v1/payment-intents");
        assertThat(body.path("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(body.path("correlation_id").asText()).isEqualTo("corr-12345678");
        assertThat(body.has("correlationId")).isFalse();   // wire key is snake_case
        assertThat(body.has("Retry-After")).isFalse();
    }

    @Test
    void unauthenticatedCarriesWwwAuthenticateBearer() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();

        writer.write(request, response, new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                "Unknown, revoked, or expired API key"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(mapper.readTree(response.getContentAsString()).path("code").asText())
                .isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void retryAfterBecomesAnHttpResponseHeaderNotAJsonMember() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/wallets/x/withdrawals");
        MockHttpServletResponse response = new MockHttpServletResponse();

        writer.write(request, response, new ApiProblemException(ErrorCode.RATE_LIMITED,
                "Bucket exhausted", Map.of(ProblemDetails.RETRY_AFTER, "1")));

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
        assertThat(mapper.readTree(response.getContentAsString()).has("Retry-After")).isFalse();
    }

    @Test
    void extensionMembersUseTheOpenApiKeys() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/payment-intents/x/refund");
        MockHttpServletResponse response = new MockHttpServletResponse();

        writer.write(request, response, new ApiProblemException(ErrorCode.INSUFFICIENT_BALANCE,
                "Refund blocked", Map.of("short_wallet_ids", java.util.List.of("wallet-1"))));

        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("short_wallet_ids")).hasSize(1);
        assertThat(body.path("short_wallet_ids").get(0).asText()).isEqualTo("wallet-1");
    }

    @Test
    void aCommittedResponseIsNeverOverwritten() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setCommitted(true);

        writer.write(request, response, new ApiProblemException(ErrorCode.NOT_FOUND, "gone"));

        assertThat(response.getContentAsString()).isEmpty();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void controllerAdviceProducesTheSameDocumentAsTheFilterWriter() throws Exception {
        GlobalExceptionHandler advice = new GlobalExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MDC.put("correlationId", "corr-abcdef01");
        ApiProblemException ex = new ApiProblemException(ErrorCode.IDEMPOTENCY_IN_PROGRESS,
                "A request with this Idempotency-Key is still running", Map.of("Retry-After", "1"));

        ResponseEntity<ProblemDetail> entity = advice.apiProblem(ex, request);
        writer.write(request, response, ex);

        assertThat(entity.getStatusCode().value()).isEqualTo(response.getStatus());
        assertThat(entity.getHeaders().getFirst("Retry-After")).isEqualTo("1");
        assertThat(entity.getHeaders().getFirst("X-Correlation-ID")).isEqualTo("corr-abcdef01");
        assertThat(entity.getBody().getProperties().get("code")).isEqualTo("IDEMPOTENCY_IN_PROGRESS");
        assertThat(entity.getBody().getProperties().get("correlation_id")).isEqualTo("corr-abcdef01");
        assertThat(entity.getBody().getType().toString())
                .isEqualTo("https://payflow.dev/problems/idempotency-in-progress");
    }
}
