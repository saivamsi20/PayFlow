package com.payflow.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/** JWT authentication for user calls (FR-1.5). */
@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwtService;

    public JwtAuthFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String header = request.getHeader(AuthHeaders.AUTHORIZATION);
        if (header == null) {
            return true;
        }
        String trimmed = header.trim();
        return trimmed.startsWith("Bearer sk_test_") || trimmed.startsWith("Bearer pk_test_");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!request.getHeader(AuthHeaders.AUTHORIZATION).trim().startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }
        String jwt = AuthHeaders.requireBearer(request);
        Claims claims = jwtService.verify(jwt);
        UserAuthentication authentication = new UserAuthentication(
                UUID.fromString(claims.getSubject()),
                UUID.fromString(claims.get("org", String.class)),
                com.payflow.tenancy.Role.valueOf(claims.get("role", String.class)));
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
