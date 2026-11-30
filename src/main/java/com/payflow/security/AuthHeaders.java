package com.payflow.security;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** Shared helpers for the bearer-token filters (JWT or API key). */
public final class AuthHeaders {

    public static final String AUTHORIZATION = "Authorization";

    private AuthHeaders() {
    }

    /** Returns the bearer token or throws 401 UNAUTHENTICATED. */
    public static String requireBearer(HttpServletRequest request) {
        String header = request.getHeader(AUTHORIZATION);
        if (header == null || !header.startsWith("Bearer ") || header.length() <= 7) {
            throw new ApiProblemException(ErrorCode.UNAUTHENTICATED, "Missing bearer credential");
        }
        return header.substring(7).trim();
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void putOrganization(UUID organizationId) {
        if (organizationId != null) {
            MDC.put("organizationId", organizationId.toString());
        }
    }
}
