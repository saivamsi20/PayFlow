package com.payflow.outbox;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FR-5.6 signature format and Story 5's verification semantics:
 * t=<unix seconds>,v1=<64 hex> where v1 = HMAC-SHA256(secret, "t.body").
 */
class WebhookSignatureTest {

    private final WebhookSignature signature = new WebhookSignature();
    private static final String SECRET = "whsec_test_secret_001";

    @Test
    void deterministicHmacMatchesReferenceVerifier() {
        byte[] body = "{\"id\":\"evt_5001\"}".getBytes(StandardCharsets.UTF_8);
        long t = 1763900000L;
        String header = signature.sign(SECRET, body, t);
        assertThat(header).startsWith("t=1763900000,v1=");
        String v1 = header.substring(header.indexOf("v1=") + 3);
        assertThat(v1).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(signature.verify(SECRET, body, t, v1)).isTrue();
    }

    @Test
    void oneByteBodyChangeFailsVerification() {
        byte[] body = "{\"id\":\"evt_5001\"}".getBytes(StandardCharsets.UTF_8);
        long t = 1763900000L;
        String v1 = signature.hmac(SECRET, t + "." + new String(body, StandardCharsets.UTF_8));
        byte[] tampered = "{\"id\":\"evt_5002\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(signature.verify(SECRET, tampered, t, v1)).isFalse();
    }

    @Test
    void wrongTimestampFailsVerification() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        String v1 = signature.hmac(SECRET, "1763900000." + new String(body, StandardCharsets.UTF_8));
        assertThat(signature.verify(SECRET, body, 1763900001L, v1)).isFalse();
    }
}
