package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.security.ApiKeyAuthenticator;
import com.payflow.security.AuthHeaders;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * API key lifecycle (FR-1.6, FR-1.8, FR-1.9): generation of pk_test_ /
 * sk_test_ + 32 Base62 characters, rotation with a 24-hour grace period,
 * and revocation with synchronous Redis eviction so the next request with
 * the revoked key fails within 1 second.
 */
@Service
public class ApiKeyService implements ApiKeyAuthenticator.ApiKeyLookup {

    private static final String BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final String CACHE_PREFIX = "authkey:";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration ROTATION_GRACE = Duration.ofHours(24);

    private final ApiKeyRepository apiKeys;
    private final StringRedisTemplate redis;
    private final Executor async = Executors.newVirtualThreadPerTaskExecutor();

    public ApiKeyService(ApiKeyRepository apiKeys, StringRedisTemplate redis) {
        this.apiKeys = apiKeys;
        this.redis = redis;
    }

    /** Returns the full plaintext key exactly once (FR-1.6). */
    @Transactional
    public IssuedKey create(UUID organizationId, ApiKey.Type type) {
        String key = generate(type);
        ApiKey row = new ApiKey(organizationId, type,
                AuthHeaders.sha256Hex(key), key.substring(0, 12), key.substring(key.length() - 4));
        apiKeys.save(row);
        return new IssuedKey(row.getId(), key);
    }

    @Transactional
    public IssuedKey rotate(UUID organizationId, UUID keyId) {
        ApiKey old = load(organizationId, keyId);
        String key = generate(old.getType());
        ApiKey fresh = new ApiKey(organizationId, old.getType(),
                AuthHeaders.sha256Hex(key), key.substring(0, 12), key.substring(key.length() - 4));
        apiKeys.save(fresh);
        old.setExpiresAt(Instant.now().plus(ROTATION_GRACE));
        apiKeys.save(old);
        return new IssuedKey(fresh.getId(), key);
    }

    @Transactional
    public void revoke(UUID organizationId, UUID keyId) {
        ApiKey key = load(organizationId, keyId);
        key.revoke();
        apiKeys.save(key);
        // Same-call cache eviction (FR-1.9): next request 401s within 1 s.
        try {
            redis.delete(CACHE_PREFIX + key.getKeyHash());
        } catch (RuntimeException ignored) {
            // DB status is authoritative even when the cache is unreachable
        }
    }

    private ApiKey load(UUID organizationId, UUID keyId) {
        ApiKey key = apiKeys.findById(keyId)
                .orElseThrow(() -> new ApiProblemException(ErrorCode.NOT_FOUND, "API key not found"));
        if (!key.getOrganizationId().equals(organizationId)) {
            throw new ApiProblemException(ErrorCode.NOT_FOUND, "API key not found");
        }
        return key;
    }

    private static String generate(ApiKey.Type type) {
        StringBuilder sb = new StringBuilder(type == ApiKey.Type.PUBLISHABLE ? "pk_test_" : "sk_test_");
        for (int i = 0; i < 32; i++) {
            sb.append(BASE62.charAt(RANDOM.nextInt(BASE62.length())));
        }
        return sb.toString();
    }

    // --- ApiKeyAuthenticator.ApiKeyLookup -----------------------------------

    @Override
    public Optional<ApiKeyAuthenticator.ApiKeyRecord> byHash(String hash) {
        return apiKeys.findByKeyHash(hash)
                .filter(k -> k.getStatus() == ApiKey.Status.ACTIVE)
                .map(k -> new ApiKeyAuthenticator.ApiKeyRecord(
                        k.getId(), k.getOrganizationId(),
                        k.getType() == ApiKey.Type.SECRET, true));
    }

    @Override
    public void markUsedAsync(UUID keyId) {
        async.execute(() -> apiKeys.findById(keyId).ifPresent(k -> {
            k.setLastUsedAt(Instant.now());
            apiKeys.save(k);
        }));
    }

    public record IssuedKey(UUID id, String fullKey) {
    }
}
