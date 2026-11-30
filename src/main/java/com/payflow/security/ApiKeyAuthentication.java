package com.payflow.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * SecurityContext principal for an API-key-authenticated call (FR-1.7).
 * A pk_test_ key may create, authorize and read PaymentIntents; an
 * sk_test_ key may additionally capture, settle and refund. All other
 * actions require a user JWT.
 */
public final class ApiKeyAuthentication implements Authentication {

    public static final String AUTH_CREATE = "SCOPE_PAYMENT_CREATE";
    public static final String AUTH_CAPTURE = "SCOPE_PAYMENT_CAPTURE";
    public static final String AUTH_READ = "SCOPE_PAYMENT_READ";

    private final UUID apiKeyId;
    private final UUID organizationId;
    private final boolean secretKey;
    private final List<GrantedAuthority> authorities;

    public ApiKeyAuthentication(UUID apiKeyId, UUID organizationId, boolean secretKey) {
        this.apiKeyId = apiKeyId;
        this.organizationId = organizationId;
        this.secretKey = secretKey;
        this.authorities = secretKey
                ? List.of(new SimpleGrantedAuthority(AUTH_CREATE),
                        new SimpleGrantedAuthority(AUTH_CAPTURE),
                        new SimpleGrantedAuthority(AUTH_READ))
                : List.of(new SimpleGrantedAuthority(AUTH_CREATE),
                        new SimpleGrantedAuthority(AUTH_READ));
    }

    public UUID getApiKeyId() {
        return apiKeyId;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public boolean isSecretKey() {
        return secretKey;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public Object getDetails() {
        return null;
    }

    @Override
    public Object getPrincipal() {
        return apiKeyId;
    }

    @Override
    public boolean isAuthenticated() {
        return true;
    }

    @Override
    public void setAuthenticated(boolean authenticated) {
        throw new UnsupportedOperationException();
    }

    @Override
    public String getName() {
        return apiKeyId.toString();
    }
}
