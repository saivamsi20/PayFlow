package com.payflow.idempotency;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FR-4.1 key format and FR-4.2 fingerprint canonicalization. */
class FingerprinterTest {

    private final Fingerprinter fingerprinter = new Fingerprinter();

    @Test
    void acceptsValidKeys() {
        assertThatCode(() -> fingerprinter.requireValidKey("idem-9c1f2a7e4b6d4f10"))
                .doesNotThrowAnyException();
        assertThatCode(() -> fingerprinter.requireValidKey("A-Z_0-9a-z_123456789"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMissingShortOrOddKeys() {
        assertThatThrownBy(() -> fingerprinter.requireValidKey(null))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class)
                .hasMessageContaining("Idempotency-Key");
        assertThatThrownBy(() -> fingerprinter.requireValidKey("short-key"))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class);
        assertThatThrownBy(() -> fingerprinter.requireValidKey("has spaces 123456789"))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class);
        assertThatThrownBy(() -> fingerprinter.requireValidKey("x".repeat(65)))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class);
    }

    @Test
    void samePayloadDifferentKeyOrderSameFingerprint() {
        String a = fingerprinter.fingerprint("POST", "/v1/payment-intents",
                "{\"amount\":100000,\"currency\":\"INR\"}");
        String b = fingerprinter.fingerprint("POST", "/v1/payment-intents",
                "{\"currency\":\"INR\",\"amount\":100000}");
        assertThat(a).isEqualTo(b);
    }

    @Test
    void differentValueDifferentFingerprint() {
        String a = fingerprinter.fingerprint("POST", "/v1/payment-intents",
                "{\"amount\":100000,\"currency\":\"INR\"}");
        String b = fingerprinter.fingerprint("POST", "/v1/payment-intents",
                "{\"amount\":250000,\"currency\":\"INR\"}");
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void methodAndPathArePartOfTheFingerprint() {
        String body = "{\"amount\":100000,\"currency\":\"INR\"}";
        String create = fingerprinter.fingerprint("POST", "/v1/payment-intents", body);
        String capture = fingerprinter.fingerprint("POST",
                "/v1/payment-intents/pi-1/capture", body);
        assertThat(create).isNotEqualTo(capture);
    }
}
