package com.payflow.common;

import com.payflow.common.error.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRD 7.6 error catalog plus an explicit HTTP 405 method-not-allowed code
 * and INTERNAL_ERROR as the documented 500 fallback.
 */
class ErrorCodeTest {

    @Test
    void catalogHasOneEntryPerHttpStatusAsSpecified() {
        assertStatus(ErrorCode.VALIDATION_FAILED, 400);
        assertStatus(ErrorCode.IDEMPOTENCY_KEY_REQUIRED, 400);
        assertStatus(ErrorCode.UNAUTHENTICATED, 401);
        assertStatus(ErrorCode.REFRESH_TOKEN_REUSED, 401);
        assertStatus(ErrorCode.PAYMENT_DECLINED, 402);
        assertStatus(ErrorCode.FORBIDDEN, 403);
        assertStatus(ErrorCode.CHAOS_DISABLED, 403);
        assertStatus(ErrorCode.NOT_FOUND, 404);
        assertStatus(ErrorCode.METHOD_NOT_ALLOWED, 405);
        assertStatus(ErrorCode.INVALID_STATE_TRANSITION, 409);
        assertStatus(ErrorCode.IDEMPOTENCY_IN_PROGRESS, 409);
        assertStatus(ErrorCode.WALLET_BUSY, 409);
        assertStatus(ErrorCode.CONCURRENT_MODIFICATION, 409);
        assertStatus(ErrorCode.EMAIL_ALREADY_REGISTERED, 409);
        assertStatus(ErrorCode.IDEMPOTENCY_KEY_REUSED, 422);
        assertStatus(ErrorCode.INSUFFICIENT_BALANCE, 422);
        assertStatus(ErrorCode.SPLIT_RULES_INVALID, 422);
        assertStatus(ErrorCode.SPLIT_FIXED_EXCEEDS_AMOUNT, 422);
        assertStatus(ErrorCode.CURRENCY_MISMATCH, 422);
        assertStatus(ErrorCode.RATE_LIMITED, 429);
        assertStatus(ErrorCode.DEPENDENCY_UNAVAILABLE, 503);
        assertStatus(ErrorCode.INTERNAL_ERROR, 500);
    }

    @Test
    void catalogHasThePrdCodesAndMethodHandlingPlusInternalFallback() {
        assertThat(ErrorCode.values()).hasSize(22);
        // every code has a non-empty title
        for (ErrorCode code : ErrorCode.values()) {
            assertThat(code.title()).isNotBlank();
        }
    }

    private static void assertStatus(ErrorCode code, int expected) {
        assertThat(code.httpStatus().value())
                .as("%s must be HTTP %d", code.name(), expected)
                .isEqualTo(expected);
    }
}
