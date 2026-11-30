package com.payflow.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * API key authentication (FR-1.6, FR-1.7, FR-1.9): Bearer pk_test_/sk_test_
 * keys. The presented key is hashed and looked up (Redis cache first); the
 * resulting ApiKeyAuthentication carries the key's org and scope. Revoked
 * keys were evicted at revoke time and 401 within 1 s.
 */
@Component
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    private final ApiKeyAuthenticator authenticator;

    public ApiKeyAuthFilter(ApiKeyAuthenticator authenticator) {
        this.authenticator = authenticator;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String header = request.getHeader(AuthHeaders.AUTHORIZATION);
        if (header == null) {
            return true;
        }
        String trimmed = header.trim();
        return !trimmed.startsWith("Bearer sk_test_") && !trimmed.startsWith("Bearer pk_test_");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String presented = AuthHeaders.requireBearer(request);
        ApiKeyAuthentication authentication = authenticator.authenticate(presented);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        AuthHeaders.putOrganization(authentication.getOrganizationId());
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
            MDC.remove("organizationId");
        }
    }
}
