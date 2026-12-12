package com.payflow.common.error;

import org.springframework.http.HttpStatus;

/**
 * The complete error catalog of PRD 7.6 — one code, one HTTP status.
 * Every error the API returns maps to exactly one of these values.
 */
public enum ErrorCode {

    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Malformed body or parameter"),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "HTTP method is not supported"),
    IDEMPOTENCY_KEY_REQUIRED(HttpStatus.BAD_REQUEST, "Missing or malformed Idempotency-Key"),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Missing, invalid, expired, or revoked credential"),
    REFRESH_TOKEN_REUSED(HttpStatus.UNAUTHORIZED, "Reuse of a rotated refresh token"),
    PAYMENT_DECLINED(HttpStatus.PAYMENT_REQUIRED, "Authorization declined"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "Role or key scope denies the action"),
    CHAOS_DISABLED(HttpStatus.FORBIDDEN, "Chaos header or toggle while chaos is off"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "Resource missing or owned by another tenant"),
    INVALID_STATE_TRANSITION(HttpStatus.CONFLICT, "Action not allowed from the current state"),
    IDEMPOTENCY_IN_PROGRESS(HttpStatus.CONFLICT, "Same key still running"),
    WALLET_BUSY(HttpStatus.CONFLICT, "Wallet lock not acquired within 2 s"),
    CONCURRENT_MODIFICATION(HttpStatus.CONFLICT, "Optimistic lock retries exhausted"),
    EMAIL_ALREADY_REGISTERED(HttpStatus.CONFLICT, "Duplicate user email"),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_ENTITY, "Same key, different payload"),
    INSUFFICIENT_BALANCE(HttpStatus.UNPROCESSABLE_ENTITY, "Wallet balance below the debit"),
    SPLIT_RULES_INVALID(HttpStatus.UNPROCESSABLE_ENTITY, "Rule set fails a FR-3.3 rule"),
    SPLIT_FIXED_EXCEEDS_AMOUNT(HttpStatus.UNPROCESSABLE_ENTITY, "FIXED rules total at least the amount"),
    CURRENCY_MISMATCH(HttpStatus.UNPROCESSABLE_ENTITY, "Currency differs from the wallet or rule set"),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Bucket exhausted"),
    DEPENDENCY_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Redis unavailable on a financial mutation"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected server error");

    private final HttpStatus httpStatus;
    private final String title;

    ErrorCode(HttpStatus httpStatus, String title) {
        this.httpStatus = httpStatus;
        this.title = title;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public String title() {
        return title;
    }
}
