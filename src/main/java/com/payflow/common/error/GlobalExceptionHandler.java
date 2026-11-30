package com.payflow.common.error;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.URI;

/**
 * RFC 7807 error contract (PRD 7.6): application/problem+json with
 * type, title, status, detail, instance plus the code and correlationId
 * extension fields.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(ApiProblemException.class)
    public ResponseEntity<ProblemDetail> apiProblem(ApiProblemException ex, HttpServletRequest req) {
        ProblemDetail pd = ProblemDetail.forStatus(ex.code().httpStatus());
        pd.setTitle(ex.code().title());
        pd.setDetail(ex.getMessage());
        pd.setInstance(URI.create(req.getRequestURI()));
        pd.setProperty("code", ex.code().name());
        pd.setProperty("correlationId", MDC.get("correlationId"));
        ex.extensions().forEach(pd::setProperty);
        return ResponseEntity.status(ex.code().httpStatus())
                .header("X-Correlation-ID", String.valueOf(MDC.get("correlationId")))
                .body(pd);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> validation(MethodArgumentNotValidException ex, HttpServletRequest req) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(GlobalExceptionHandler::fieldMessage)
                .findFirst()
                .orElse("Malformed body");
        return apiProblem(new ApiProblemException(ErrorCode.VALIDATION_FAILED, detail), req);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> noResource(NoResourceFoundException ex, HttpServletRequest req) {
        return apiProblem(new ApiProblemException(ErrorCode.NOT_FOUND, "Resource not found"), req);
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ResponseEntity<ProblemDetail> internal(Exception ex, HttpServletRequest req) {
        // Never invent a code outside the catalog (HLD 4.7).
        return apiProblem(new ApiProblemException(ErrorCode.INTERNAL_ERROR, "Unexpected server error"), req);
    }

    private static String fieldMessage(org.springframework.validation.FieldError fe) {
        return fe.getField() + ": " + fe.getDefaultMessage();
    }
}
