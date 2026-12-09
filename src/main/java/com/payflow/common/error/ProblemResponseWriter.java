package com.payflow.common.error;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes RFC 7807 problem+json straight to the response. Used by servlet
 * filters and Spring Security handlers, which run before the
 * DispatcherServlet and therefore never reach {@link GlobalExceptionHandler}
 * (PRD 7.6). The controller advice reuses the same document and header
 * builders so every error has one shape.
 */
@Component
public class ProblemResponseWriter {

    private final ObjectMapper mapper;

    public ProblemResponseWriter(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public void write(HttpServletRequest request, HttpServletResponse response,
                      ApiProblemException ex) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        String correlationId = MDC.get("correlationId");
        response.setStatus(ex.code().httpStatus().value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        httpHeaders(ex, correlationId).forEach((name, values) -> values.forEach(
                value -> response.setHeader(name, value)));
        mapper.writeValue(response.getOutputStream(), wireBody(ProblemDetails.of(ex.code(),
                ex.getMessage(), ex.extensions(), URI.create(request.getRequestURI()),
                correlationId)));
    }

    /**
     * The OpenAPI `Problem` object as a plain map: the five RFC 7807 members
     * followed by the extension members, flattened the way Spring MVC renders
     * ProblemDetail. Done by hand so the wire shape never depends on which
     * ObjectMapper or mixins are in play.
     */
    static Map<String, Object> wireBody(ProblemDetail problem) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (problem.getType() != null) {
            body.put("type", problem.getType().toString());
        }
        if (problem.getTitle() != null) {
            body.put("title", problem.getTitle());
        }
        body.put("status", problem.getStatus());
        if (problem.getDetail() != null) {
            body.put("detail", problem.getDetail());
        }
        if (problem.getInstance() != null) {
            body.put("instance", problem.getInstance().toString());
        }
        body.putAll(problem.getProperties());
        return body;
    }

    /** X-Correlation-ID always; WWW-Authenticate on 401; Retry-After when the code says so. */
    public static HttpHeaders httpHeaders(ApiProblemException ex, String correlationId) {
        HttpHeaders headers = new HttpHeaders();
        if (correlationId != null) {
            headers.set("X-Correlation-ID", correlationId);
        }
        if (ex.code() == ErrorCode.UNAUTHENTICATED) {
            headers.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        Object retryAfter = ex.extensions().get(ProblemDetails.RETRY_AFTER);
        if (retryAfter != null) {
            headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
        }
        return headers;
    }
}
