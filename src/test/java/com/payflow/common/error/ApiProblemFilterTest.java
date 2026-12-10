package com.payflow.common.error;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Filter-chain rejections (400 / 401 / 403 / 409 / 422 / 429 / 503) used to
 * escape as the container's generic 500 because @RestControllerAdvice never
 * sees them. ApiProblemFilter turns them into RFC 7807.
 */
class ApiProblemFilterTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ApiProblemFilter filter =
            new ApiProblemFilter(new ProblemResponseWriter(mapper));

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void idempotencyRejectionBecomesA400Problem() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MDC.put("correlationId", "corr-40000001");

        filter.doFilter(request, response, (req, res) -> {
            throw new ApiProblemException(ErrorCode.IDEMPOTENCY_KEY_REQUIRED,
                    "Idempotency-Key must be 16-64 characters");
        });

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getHeader("X-Correlation-ID")).isEqualTo("corr-40000001");
        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(body.path("correlation_id").asText()).isEqualTo("corr-40000001");
    }

    @Test
    void inProgressRejectionBecomesA409ProblemWithRetryAfter() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/payment-intents/x/capture");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            throw new ApiProblemException(ErrorCode.IDEMPOTENCY_IN_PROGRESS,
                    "A request with this Idempotency-Key is still running", Map.of("Retry-After", "1"));
        });

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
        assertThat(mapper.readTree(response.getContentAsString()).path("code").asText())
                .isEqualTo("IDEMPOTENCY_IN_PROGRESS");
    }

    @Test
    void unauthenticatedRejectionBecomesA401ProblemWithWwwAuthenticate() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            throw new ApiProblemException(ErrorCode.UNAUTHENTICATED, "Missing bearer credential");
        });

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(mapper.readTree(response.getContentAsString()).path("code").asText())
                .isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void rateLimitAndDependencyRejectionsKeepTheirStatusAndHeaders() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setHeader("X-RateLimit-Remaining", "0");

        filter.doFilter(request, response, (req, res) -> {
            throw new ApiProblemException(ErrorCode.RATE_LIMITED, "Bucket exhausted",
                    Map.of("Retry-After", "1"));
        });

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
        assertThat(response.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(mapper.readTree(response.getContentAsString()).path("code").asText())
                .isEqualTo("RATE_LIMITED");
    }

    @Test
    void unexpectedFilterFailuresBecomeA500ProblemWithoutLeakingDetails() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            throw new IllegalStateException("jdbc password is hunter2");
        });

        assertThat(response.getStatus()).isEqualTo(500);
        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.path("code").asText()).isEqualTo("INTERNAL_ERROR");
        assertThat(response.getContentAsString()).doesNotContain("hunter2");
    }

    @Test
    void cleanChainsPassThroughUntouched() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/payment-intents");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            ((jakarta.servlet.http.HttpServletResponse) res).setStatus(201);
            res.getWriter().write("{\"ok\":true}");
        });

        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(response.getContentAsString()).isEqualTo("{\"ok\":true}");
    }

    @Test
    void methodSecurityDenialsAre403Not500() {
        GlobalExceptionHandler advice = new GlobalExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest("POST",
                "/v1/payment-intents/x/capture");

        var entity = advice.accessDenied(new AccessDeniedException("DENIED"), request);

        assertThat(entity.getStatusCode().value()).isEqualTo(403);
        assertThat(entity.getBody().getProperties().get("code")).isEqualTo("FORBIDDEN");
        assertThat(entity.getBody().getType().toString())
                .isEqualTo("https://payflow.dev/problems/forbidden");
    }
}
