package com.payflow.common.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * RFC 7807 error contract (PRD 7.6) for exceptions raised inside the
 * DispatcherServlet: application/problem+json with type, title, status,
 * detail, instance plus the code and correlation_id extension fields. Filter
 * and security rejections use {@link ProblemResponseWriter}, which builds
 * the same document.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiProblemException.class)
    public ResponseEntity<ProblemDetail> apiProblem(ApiProblemException ex, HttpServletRequest req) {
        String correlationId = MDC.get("correlationId");
        HttpHeaders headers = ProblemResponseWriter.httpHeaders(ex, correlationId);
        return ResponseEntity.status(ex.code().httpStatus()).headers(headers)
                .body(ProblemDetails.of(ex.code(), ex.getMessage(), ex.extensions(),
                        URI.create(req.getRequestURI()), correlationId));
    }

    /** @PreAuthorize denials surface here as AccessDeniedException; answer 403, never 500. */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> accessDenied(AccessDeniedException ex,
                                                      HttpServletRequest req) {
        return apiProblem(ApiProblemException.forbidden("Role or key scope denies the action"), req);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> validation(MethodArgumentNotValidException ex,
                                                    HttpServletRequest req) {
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(GlobalExceptionHandler::fieldError)
                .toList();
        String detail = errors.isEmpty() ? "Malformed body"
                : errors.get(0).get("field") + ": " + errors.get(0).get("message");
        return apiProblem(new ApiProblemException(ErrorCode.VALIDATION_FAILED, detail,
                Map.<String, Object>of("errors", errors)), req);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> unreadable(HttpMessageNotReadableException ex,
                                                    HttpServletRequest req) {
        return apiProblem(new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                "Request body is not valid JSON"), req);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> noResource(NoResourceFoundException ex,
                                                    HttpServletRequest req) {
        return apiProblem(ApiProblemException.notFound(), req);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> methodNotAllowed(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest req) {
        return apiProblem(new ApiProblemException(ErrorCode.METHOD_NOT_ALLOWED,
                "HTTP method is not supported for this resource"), req);
    }

    @ExceptionHandler({MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class, DateTimeParseException.class})
    public ResponseEntity<ProblemDetail> invalidParameter(Exception ex,
                                                           HttpServletRequest req) {
        return apiProblem(new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                "A required request parameter is missing or invalid"), req);
    }

    /** Never invent a code outside the catalog (HLD 4.7); the cause stays in the log. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> internal(Exception ex, HttpServletRequest req) {
        log.error("Unhandled error on {} {}", req.getMethod(), req.getRequestURI(), ex);
        return apiProblem(new ApiProblemException(ErrorCode.INTERNAL_ERROR,
                "Unexpected server error"), req);
    }

    private static Map<String, String> fieldError(org.springframework.validation.FieldError fe) {
        return Map.of("field", fe.getField(), "message", String.valueOf(fe.getDefaultMessage()));
    }
}
