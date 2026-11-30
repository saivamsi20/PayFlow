package com.payflow.common.error;

import java.util.Collections;
import java.util.Map;

/**
 * Typed exception carrying a PRD 7.6 error code. Rendered as RFC 7807
 * ProblemDetail by {@link GlobalExceptionHandler}.
 */
public class ApiProblemException extends RuntimeException {

    private final ErrorCode code;
    private final Map<String, Object> extensions;

    public ApiProblemException(ErrorCode code, String detail) {
        this(code, detail, Map.of());
    }

    public ApiProblemException(ErrorCode code, String detail, Map<String, Object> extensions) {
        super(detail);
        this.code = code;
        this.extensions = extensions == null ? Map.of() : Collections.unmodifiableMap(extensions);
    }

    public ErrorCode code() {
        return code;
    }

    /** Cross-tenant resources surface as 404, never 403 (FR-1.10, PRD 3.2). */
    public static ApiProblemException notFound() {
        return new ApiProblemException(ErrorCode.NOT_FOUND, "Resource not found");
    }

    public static ApiProblemException forbidden(String detail) {
        return new ApiProblemException(ErrorCode.FORBIDDEN, detail);
    }

    /** Extra ProblemDetail fields such as shortWalletIds or failedRuleNumber. */
    public Map<String, Object> extensions() {
        return extensions;
    }
}
