# Webhook Signature Verification (FR-5.6 reference verifier)

PayFlow signs every webhook delivery with an HMAC-SHA256 signature carried
in the `X-PayFlow-Signature` header:

```
X-PayFlow-Signature: t=<unix seconds>,v1=<64 lowercase hex characters>
```

where `v1` is

```
v1 = HMAC-SHA256(key     = endpoint secret (whsec_...),
                 message = "<t>.<raw request body>")
```

The `<t>.` prefix and the **raw, un-parsed body bytes** are exactly what
was signed — do not re-serialize JSON before verifying.

Receivers must:
1. recompute `v1` over the raw body with the timestamp from the header,
2. compare in constant time (e.g. `MessageDigest.isEqual`),
3. reject timestamps older than 300 seconds (replay window).

## Java reference verifier

```java
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class WebhookVerifier {

    public static boolean verify(String secret, byte[] rawBody,
                                 String header, long nowUnixSeconds) {
        // parse t=...,v1=...
        long t;
        String expectedV1;
        try {
            String[] parts = header.split(",");
            t = Long.parseLong(parts[0].substring(2).trim());
            expectedV1 = parts[1].substring(3).trim();
        } catch (RuntimeException e) {
            return false;
        }
        if (nowUnixSeconds - t > 300) {
            return false; // replay window exceeded (FR-5.6)
        }
        String computed = hmac(secret, t + "." + new String(rawBody, StandardCharsets.UTF_8));
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.UTF_8),
                expectedV1.getBytes(StandardCharsets.UTF_8));
    }

    static String hmac(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
```

## curl smoke test

```bash
# capture the body and headers PayFlow sends, then verify by recomputing:
BODY='{"id":"evt_...","type":"payment_intent.captured",...}'
T=$(echo "$PAYFLOW_SIGNATURE" | sed -E 's/^t=([0-9]+),v1=.*/\1/')
V1=$(echo "$PAYFLOW_SIGNATURE" | sed -E 's/^t=[0-9]+,v1=(.*)/\1/')
COMPUTED=$(printf '%s.%s' "$T" "$BODY" | openssl dgst -sha256 -hmac "$PAYFLOW_SECRET" -r | cut -d' ' -f1)
[ "$COMPUTED" = "$V1" ] && echo "signature valid" || echo "signature INVALID"
```

## Notes

- The endpoint secret is shown exactly once at endpoint creation and is
  stored encrypted (AES-256-GCM) on the PayFlow side.
- `X-Correlation-ID` is present on every delivery; echo it in your logs.
- First attempts for one PaymentIntent keep order (Kafka partition key);
  retries may arrive later than newer events — order by the event `id`
  and `created_at` fields, never by arrival time (FR-5.11).
