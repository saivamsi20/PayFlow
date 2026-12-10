package com.payflow.common.chaos;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;

/**
 * FR-7.7 / FR-7.8: a request carrying X-PayFlow-Chaos-Delay-Ms makes the
 * server commit the work first and then delay the response, so the client
 * aborts and can retry with the same Idempotency-Key. When chaos is
 * disabled the header is answered with 403 CHAOS_DISABLED.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ChaosDelayFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-PayFlow-Chaos-Delay-Ms";
    private static final long MAX_DELAY_MS = 10_000;

    private final ChaosGuard chaosGuard;

    public ChaosDelayFilter(ChaosGuard chaosGuard) {
        this.chaosGuard = chaosGuard;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String raw = request.getHeader(HEADER);
        if (raw == null) {
            chain.doFilter(request, response);
            return;
        }
        chaosGuard.requireEnabled();
        long delayMs;
        try {
            delayMs = Math.min(Long.parseLong(raw), MAX_DELAY_MS);
        } catch (NumberFormatException e) {
            throw new com.payflow.common.error.ApiProblemException(
                    com.payflow.common.error.ErrorCode.VALIDATION_FAILED,
                    "X-PayFlow-Chaos-Delay-Ms must be a number");
        }
        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(request, wrapper);   // work commits inside the chain
        } finally {
            try {
                Thread.sleep(delayMs);          // then delay the response
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            wrapper.copyBodyToResponse();
        }
    }
}
