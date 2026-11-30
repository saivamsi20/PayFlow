package com.payflow.outbox;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

/**
 * FR-5.6: X-PayFlow-Signature: t=<unix seconds>,v1=<64 hex chars> where
 * v1 = HMAC-SHA256(secret, "<t>.<raw body>").
 */
@Component
public class WebhookSignature {

    public static final String HEADER = "X-PayFlow-Signature";

    public String sign(String secret, byte[] body) {
        long t = Instant.now().getEpochSecond();
        return sign(secret, body, t);
    }

    public String sign(String secret, byte[] body, long unixSeconds) {
        String mac = hmac(secret, unixSeconds + "." + new String(body, StandardCharsets.UTF_8));
        return "t=" + unixSeconds + ",v1=" + mac;
    }

    public String hmac(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Constant-time comparison for the reference verifier semantics. */
    public boolean verify(String secret, byte[] body, long unixSeconds, String expectedV1) {
        String computed = hmac(secret, unixSeconds + "." + new String(body, StandardCharsets.UTF_8));
        return MessageDigest.isEqual(computed.getBytes(StandardCharsets.UTF_8),
                expectedV1.getBytes(StandardCharsets.UTF_8));
    }
}
