package com.payflow.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/**
 * Idempotency protection (FR-4.1 - FR-4.5) for the six mutating financial
 * endpoints. Redis record idem:{organizationId}:{key}: IN_PROGRESS for
 * 30 s, COMPLETED (cached response) for 24 h. Replays return the cached
 * bytes with Idempotent-Replayed: true. 429 / 5xx / WALLET_BUSY /
 * CONCURRENT_MODIFICATION delete the record so the client can retry the
 * same key.
 */
@Component
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";
    private static final String PREFIX = "idem:";

    private final Fingerprinter fingerprinter;
    private final StringRedisTemplate redis;
    private final IdempotencyProperties properties;
    private final ObjectMapper mapper = new ObjectMapper();
    private final io.micrometer.core.instrument.MeterRegistry meters;

    public IdempotencyFilter(Fingerprinter fingerprinter, StringRedisTemplate redis,
                             IdempotencyProperties properties,
                             io.micrometer.core.instrument.MeterRegistry meters) {
        this.fingerprinter = fingerprinter;
        this.redis = redis;
        this.properties = properties;
        this.meters = meters;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        return !(path.equals("/v1/payment-intents")
                || path.matches("^/v1/payment-intents/[0-9a-fA-F\\-]+/(authorize|capture|settle|refund)$")
                || path.matches("^/v1/wallets/[0-9a-fA-F\\-]+/withdrawals$"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String key = request.getHeader("Idempotency-Key");
        fingerprinter.requireValidKey(key);

        UUID organizationId = callerOrganization();
        String redisKey = PREFIX + organizationId + ":" + key;

        // Wrap first so the controller can still read the body.
        String rawBody = new String(request.getInputStream().readAllBytes(),
                charsetOf(request));
        ReplayableRequest wrappedRequest = new ReplayableRequest(request, rawBody);

        String fingerprint = fingerprinter.fingerprint(request.getMethod(),
                request.getRequestURI(), rawBody);

        IdempotencyRecord existing = tryLookup(redisKey);
        if (existing != null) {
            if (!existing.getFingerprint().equals(fingerprint)) {
                meters.counter("payflow_idempotency_conflicts_total").increment();   // PRD 7.5
                throw new ApiProblemException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                        "Idempotency-Key was already used with a different payload");
            }
            if (existing.getStatus() == IdempotencyRecord.Status.COMPLETED) {
                meters.counter("payflow_idempotency_replays_total").increment();   // PRD 7.5
                writeReplay(response, existing);
                return;
            }
            meters.counter("payflow_idempotency_conflicts_total").increment();
            throw inProgress();
        }

        if (!claim(redisKey, fingerprint)) {
            meters.counter("payflow_idempotency_conflicts_total").increment();
            throw inProgress();
        }

        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(wrappedRequest, wrapper);
            int status = wrapper.getStatus();
            String body = new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8);
            if (notCacheable(status, body)) {
                delete(redisKey);                       // FR-4.4: retryable with the same key
            } else if (cacheable(status)) {
                tryComplete(redisKey, fingerprint, status,
                        wrapper.getContentType() == null ? MediaType.APPLICATION_JSON_VALUE
                                : wrapper.getContentType(), body);
            } else {
                delete(redisKey);                       // 400/403/404 etc. release the key
            }
            wrapper.copyBodyToResponse();
        } catch (IOException | ServletException e) {
            delete(redisKey);
            throw e;
        } catch (RuntimeException e) {
            delete(redisKey);
            throw e;
        }
    }

    private static ApiProblemException inProgress() {
        return new ApiProblemException(ErrorCode.IDEMPOTENCY_IN_PROGRESS,
                "A request with this Idempotency-Key is still running",
                Map.of("Retry-After", "1"));
    }

    private IdempotencyRecord tryLookup(String redisKey) {
        try {
            String json = redis.opsForValue().get(redisKey);
            return json == null ? null : mapper.readValue(json, IdempotencyRecord.class);
        } catch (RuntimeException e) {
            throw dependencyDown();
        } catch (IOException e) {
            return null;
        }
    }

    private boolean claim(String redisKey, String fingerprint) {
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(redisKey,
                    serialize(IdempotencyRecord.inProgress(fingerprint)),
                    properties.inProgressTtl()));
        } catch (RuntimeException e) {
            throw dependencyDown();
        }
    }

    private void tryComplete(String redisKey, String fingerprint, int status,
                             String contentType, String body) {
        try {
            redis.opsForValue().set(redisKey, serialize(IdempotencyRecord.completed(
                    fingerprint, status, contentType, body)), properties.completedTtl());
        } catch (RuntimeException ignored) {
            // DB backstop covers replay protection when Redis flakes (FR-4.5)
        }
    }

    private void delete(String redisKey) {
        try {
            redis.delete(redisKey);
        } catch (RuntimeException ignored) {
            // best effort; the IN_PROGRESS marker expires in 30 s anyway (E14)
        }
    }

    private static ApiProblemException dependencyDown() {
        return new ApiProblemException(ErrorCode.DEPENDENCY_UNAVAILABLE,
                "Redis unavailable; financial mutations fail closed",
                Map.of("Retry-After", "5"));
    }

    /** FR-4.4 cache rules: 2xx, 402, 409 INVALID_STATE_TRANSITION, 422. */
    private boolean cacheable(int status) {
        return (status >= 200 && status < 300)
                || status == HttpStatus.PAYMENT_REQUIRED.value()
                || status == HttpStatus.CONFLICT.value()
                || status == HttpStatus.UNPROCESSABLE_ENTITY.value();
    }

    /** 429, 5xx, and 409 WALLET_BUSY / CONCURRENT_MODIFICATION are retryable. */
    private boolean notCacheable(int status, String body) {
        if (status >= HttpStatus.INTERNAL_SERVER_ERROR.value()
                || status == HttpStatus.TOO_MANY_REQUESTS.value()) {
            return true;
        }
        return status == HttpStatus.CONFLICT.value()
                && (body.contains("WALLET_BUSY") || body.contains("CONCURRENT_MODIFICATION"));
    }

    private void writeReplay(HttpServletResponse response, IdempotencyRecord record)
            throws IOException {
        response.setStatus(record.getResponseStatus());
        response.setHeader(IDEMPOTENT_REPLAYED, "true");
        response.setContentType(record.getContentType() == null
                ? MediaType.APPLICATION_JSON_VALUE : record.getContentType());
        response.getWriter().write(record.getResponseBody() == null ? "" : record.getResponseBody());
    }

    private static UUID callerOrganization() {
        var a = org.springframework.security.core.context.SecurityContextHolder.getContext()
                .getAuthentication();
        if (a instanceof com.payflow.security.UserAuthentication ua) {
            return ua.getOrganizationId();
        }
        if (a instanceof com.payflow.security.ApiKeyAuthentication ka) {
            return ka.getOrganizationId();
        }
        throw new ApiProblemException(ErrorCode.UNAUTHENTICATED, "Authentication required");
    }

    private static Charset charsetOf(HttpServletRequest request) {
        return request.getCharacterEncoding() == null
                ? StandardCharsets.UTF_8
                : Charset.forName(request.getCharacterEncoding());
    }

    private String serialize(IdempotencyRecord record) {
        try {
            return mapper.writeValueAsString(record);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Request wrapper that replays the already-read body downstream. */
    static final class ReplayableRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        ReplayableRequest(HttpServletRequest request, String body) {
            super(request);
            this.body = body.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream buffer = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return buffer.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int read() {
                    return buffer.read();
                }
            };
        }

        @Override
        public java.io.BufferedReader getReader() {
            return new java.io.BufferedReader(
                    new java.io.InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
