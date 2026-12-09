package com.payflow.common.error;

import org.springframework.http.ProblemDetail;

import java.net.URI;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the RFC 7807 document of PRD 7.6 in the shape of the OpenAPI
 * `Problem` schema: type, title, status, detail, instance, plus the
 * extension members `code` and `correlation_id` (snake_case on the wire,
 * `correlationId` only inside MDC). `type` follows
 * https://payflow.dev/problems/&lt;slug&gt;.
 */
public final class ProblemDetails {

    /** Extension key that is rendered as an HTTP header, never as a JSON member. */
    public static final String RETRY_AFTER = "Retry-After";

    public static final String TYPE_BASE = "https://payflow.dev/problems/";

    private ProblemDetails() {
    }

    public static ProblemDetail of(ErrorCode code, String detail, Map<String, Object> extensions,
                                   URI instance, String correlationId) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(code.httpStatus(), detail);
        problem.setType(URI.create(TYPE_BASE + slug(code.name())));
        problem.setTitle(code.title());
        problem.setInstance(instance);
        problem.setProperty("code", code.name());
        problem.setProperty("correlation_id", correlationId == null ? "" : correlationId);
        if (extensions != null) {
            extensions.forEach((key, value) -> {
                if (!RETRY_AFTER.equals(key)) {
                    problem.setProperty(key, value);
                }
            });
        }
        return problem;
    }

    /** SPLIT_RULES_INVALID -> split-rules-invalid */
    public static String slug(String code) {
        return code.toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
