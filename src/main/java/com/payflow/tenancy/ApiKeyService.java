package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.security.ApiKeyAuthenticator;
import com.payflow.security.AuthHeaders;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * API key lifecycle (FR-1.6, FR-1.8, FR-1.9): generation of pk_test_ /
 * sk_test_ + 32 Base62 characters, rotation with a 24-hour grace period,
 * and revocation with synchronous Redis eviction so the next request with
 * the revoked key fails within 1 second.
 *
 * Expiry is enforced on every lookup: a key past its grace period is
 * rejected even before the sweep marks it EXPIRED, and the Redis auth cache
 * carries expires_at so a cached record cannot outlive the grace period.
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
        return new IssuedKey(row.getId(), key, null, null);
    }

    /**
     * FR-1.8: the old key keeps working for 24 h (expires_at set), the new
     * key is returned once. Only an ACTIVE key that is not already rotating
     * can be rotated; its cached record is evicted so the expiry is read
     * back from the database on the next use.
     */
    @Transactional
    public IssuedKey rotate(UUID organizationId, UUID keyId) {
        ApiKey old = load(organizationId, keyId);
        if (old.getStatus() != ApiKey.Status.ACTIVE || old.getExpiresAt() != null) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "Only an ACTIVE key that is not already rotating can be rotated");
        }
        String key = generate(old.getType());
        ApiKey fresh = new ApiKey(organizationId, old.getType(),
                AuthHeaders.sha256Hex(key), key.substring(0, 12), key.substring(key.length() - 4));
        apiKeys.save(fresh);
        Instant graceEnds = Instant.now().plus(ROTATION_GRACE);
        old.setExpiresAt(graceEnds);
        apiKeys.save(old);
        evict(old.getKeyHash());
        return new IssuedKey(fresh.getId(), key, old.getId(), graceEnds);
    }

    @Transactional
    public void revoke(UUID organizationId, UUID keyId) {
        ApiKey key = load(organizationId, keyId);
        key.revoke();
        apiKeys.save(key);
        // Same-call cache eviction (FR-1.9): next request 401s within 1 s.
        evict(key.getKeyHash());
    }

    /**
     * FR-1.8 bookkeeping: a rotated key whose grace period has passed becomes
     * EXPIRED. Authentication already rejects it through isUsable(); the
     * sweep keeps the stored status truthful for the key listing.
     */
    @Scheduled(fixedDelay = 60_000)
    @Transactional
    public void expireOverdue() {
        List<ApiKey> overdue = apiKeys.findByStatusAndExpiresAtBefore(ApiKey.Status.ACTIVE,
                Instant.now());
        for (ApiKey key : overdue) {
            key.expire();
            evict(key.getKeyHash());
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

    private void evict(String keyHash) {
        try {
            redis.delete(CACHE_PREFIX + keyHash);
        } catch (RuntimeException ignored) {
            // DB status and expires_at are authoritative even when the cache is unreachable
        }
    }

    private static String generate(ApiKey.Type type) {
        StringBuilder sb = new StringBuilder(type == ApiKey.Type.PUBLISHABLE ? "pk_test_" : "sk_test_");
        for (int i = 0; i < 32; i++) {
            sb.append(BASE62.charAt(RANDOM.nextInt(BASE62.length())));
        }
        return sb.toString();
    }

    // --- ApiKeyAuthenticator.ApiKeyLookup -----------------------------------

    /** Only usable keys are returned: REVOKED, EXPIRED and past-grace keys are unknown here. */
    @Override
    public Optional<ApiKeyAuthenticator.ApiKeyRecord> byHash(String hash) {
        Instant now = Instant.now();
        return apiKeys.findByKeyHash(hash)
                .filter(k -> k.isUsable(now))
                .map(k -> new ApiKeyAuthenticator.ApiKeyRecord(
                        k.getId(), k.getOrganizationId(),
                        k.getType() == ApiKey.Type.SECRET, k.getExpiresAt()));
    }

    @Override
    public void markUsedAsync(UUID keyId) {
        async.execute(() -> apiKeys.findById(keyId).ifPresent(k -> {
            k.setLastUsedAt(Instant.now());
            apiKeys.save(k);
        }));
    }

    public record IssuedKey(UUID id, String fullKey, UUID rotatedFromId,
                            java.time.Instant previousKeyExpiresAt) {
    }
}
