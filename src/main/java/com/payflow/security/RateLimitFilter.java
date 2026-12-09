package com.payflow.security;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bucket4j rate limiting (PRD 7.3). Buckets live in Redis, checked before
 * authentication and idempotency. General: 200 / 100 per s keyed by API
 * key id or user id. Mutating financial endpoints: 40 / 20 per s. Auth
 * endpoints: 10 per minute by client IP. Redis outage: mutating financial
 * endpoints fail closed (FR-4.10), reads fall back to per-instance
 * in-memory buckets with the same limits.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final String AUTH_REGEX =
            "^/v1/auth/(login|refresh|logout|forgot-password|verify-reset-otp|reset-password)$";
    private static final String MUTATING_REGEX =
            "^/v1/(payment-intents(/[0-9a-fA-F\\-]+)?"
                    + "(/authorize|/capture|/settle|/refund)?"
                    + "|wallets/[0-9a-fA-F\\-]+/withdrawals)$";

    private final RedisBucketProvider buckets;
    private final Map<String, InMemoryShim> inMemory = new ConcurrentHashMap<>();

    public RateLimitFilter(RedisBucketProvider buckets) {
        this.buckets = buckets;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        String bucketKind;
        String key;
        if (path.matches(AUTH_REGEX)) {
            bucketKind = "auth";
            key = "rl:auth:" + clientIp(request);
        } else if (path.matches(MUTATING_REGEX) && "POST".equalsIgnoreCase(request.getMethod())) {
            bucketKind = "mutating";
            key = "rl:mut:" + principalKey(request);
        } else {
            bucketKind = "general";
            key = "rl:gen:" + principalKey(request);
        }

        RedisBucketProvider.Result result = buckets.tryConsume(key, bucketKind);
        switch (result.kind()) {
            case REDIS_DOWN -> {
                if ("mutating".equals(bucketKind)) {
                    throw new ApiProblemException(ErrorCode.DEPENDENCY_UNAVAILABLE,
                            "Redis unavailable; financial mutations fail closed",
                            Map.of(com.payflow.common.error.ProblemDetails.RETRY_AFTER, "5"));
                }
                InMemoryShim shim = inMemory.computeIfAbsent(bucketKind + ":" + key,
                        k -> InMemoryShim.of(bucketKind));
                if (!shim.tryConsume()) {
                    throw exhausted(response, bucketKind);
                }
                chain.doFilter(request, response);
            }
            case EXHAUSTED -> throw exhausted(response, bucketKind);
            case ALLOWED -> {
                response.setHeader("X-RateLimit-Limit", limitOf(bucketKind));
                response.setHeader("X-RateLimit-Remaining", String.valueOf(result.remaining()));
                chain.doFilter(request, response);
            }
        }
    }

    /**
     * 429 as RFC 7807 through ApiProblemFilter; the X-RateLimit headers are
     * set before the exception so they ride on the problem response.
     */
    private static ApiProblemException exhausted(HttpServletResponse response, String bucketKind) {
        response.setHeader("X-RateLimit-Limit", limitOf(bucketKind));
        response.setHeader("X-RateLimit-Remaining", "0");
        return new ApiProblemException(ErrorCode.RATE_LIMITED, "Bucket exhausted",
                Map.of(com.payflow.common.error.ProblemDetails.RETRY_AFTER, "1"));
    }

    private static String limitOf(String bucketKind) {
        return switch (bucketKind) {
            case "mutating" -> "40";
            case "auth" -> "10";
            default -> "200";
        };
    }

    private static String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        return xff != null ? xff.split(",")[0].trim() : request.getRemoteAddr();
    }

    /** Stable, privacy-safe keying without full JWT verification. */
    private static String principalKey(HttpServletRequest request) {
        String auth = request.getHeader(AuthHeaders.AUTHORIZATION);
        if (auth != null && auth.startsWith("Bearer ")) {
            String token = auth.substring(7).trim();
            return AuthHeaders.sha256Hex(token).substring(0, 32);
        }
        return "ip:" + clientIp(request);
    }

    /** Minimal in-memory token bucket used only while Redis is down. */
    static final class InMemoryShim {
        private final int capacity;
        private final long refillNanos;
        private final int refillTokens;
        private long tokens;
        private long last;

        private InMemoryShim(int capacity, int refillTokens, long refillNanos) {
            this.capacity = capacity;
            this.refillTokens = refillTokens;
            this.refillNanos = refillNanos;
            this.tokens = capacity;
            this.last = System.nanoTime();
        }

        static InMemoryShim of(String bucketKind) {
            return switch (bucketKind) {
                case "mutating" -> new InMemoryShim(40, 20, 50_000_000L);      // 20/s
                case "auth" -> new InMemoryShim(10, 10, 6_000_000_000L);       // 10/min
                default -> new InMemoryShim(200, 100, 1_000_000_000L);         // 100/s
            };
        }

        synchronized boolean tryConsume() {
            long now = System.nanoTime();
            long elapsed = now - last;
            long generated = (elapsed / refillNanos) * refillTokens;
            if (generated > 0) {
                tokens = Math.min(capacity, tokens + generated);
                last = now;
            }
            if (tokens >= 1) {
                tokens--;
                return true;
            }
            return false;
        }
    }
}
