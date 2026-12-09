package com.payflow.common.error;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * RFC 7807 for rejections raised in the filter chain (idempotency key checks,
 * rate limiting, bearer authentication, chaos guard) and in Spring Security,
 * all of which run before the DispatcherServlet and so never reach
 * {@link GlobalExceptionHandler}. Without this filter such rejections surface
 * as the container's generic 500. Ordered just inside the correlation filter
 * so every problem carries X-Correlation-ID.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class ApiProblemFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiProblemFilter.class);

    private final ProblemResponseWriter problems;

    public ApiProblemFilter(ProblemResponseWriter problems) {
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (ApiProblemException ex) {
            problems.write(request, response, ex);
        } catch (RuntimeException ex) {
            log.error("Unhandled failure on {} {}", request.getMethod(), request.getRequestURI(), ex);
            problems.write(request, response, new ApiProblemException(ErrorCode.INTERNAL_ERROR,
                    "Unexpected server error"));
        }
    }
}
