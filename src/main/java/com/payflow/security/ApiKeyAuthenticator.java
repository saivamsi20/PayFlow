package com.payflow.security;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Resolves a presented API key into an ApiKeyAuthentication. Redis caches
 * key -> organization/type/expires_at for 60 s; revocation evicts synchronously
 * (FR-1.9). A cached record is rejected as soon as expires_at passes, so a
 * rotated key never outlives its 24 h grace period (FR-1.8). last_used_at
 * updates asynchronously at most once per minute. The Redis auth cache is
 * best effort: on any Redis problem the DB lookup stays authoritative and
 * authentication still works.
 */
@Component
public class ApiKeyAuthenticator {

    private static final String CACHE_PREFIX = "authkey:";
    private static final String LASTUSED_PREFIX = "lastused:";
    private static final Duration CACHE_TTL = Duration.ofSeconds(60);

    private final ApiKeyLookup lookup;
    private final StringRedisTemplate redis;

    public ApiKeyAuthenticator(ApiKeyLookup lookup, StringRedisTemplate redis) {
        this.lookup = lookup;
        this.redis = redis;
    }

    public ApiKeyAuthentication authenticate(String presentedKey) {
        String hash = AuthHeaders.sha256Hex(presentedKey);
        Instant now = Instant.now();
        ApiProblemException rejected = new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                "Unknown, revoked, or expired API key");

        Optional<ApiKeyRecord> cached = cachedRecord(hash);
        if (cached.isPresent()) {
            if (!cached.get().usable(now)) {
                evict(hash);                      // grace period ended since caching
                throw rejected;
            }
            return authentication(cached.get());
        }
        ApiKeyRecord record = lookup.byHash(hash).orElseThrow(() -> rejected);
        cacheRecord(hash, record);
        return authentication(record);
    }

    private ApiKeyAuthentication authentication(ApiKeyRecord record) {
        touchLastUsed(record.id());
        return new ApiKeyAuthentication(record.id(), record.organizationId(), record.secret());
    }

    private Optional<ApiKeyRecord> cachedRecord(String hash) {
        try {
            return Optional.ofNullable(redis.opsForValue().get(CACHE_PREFIX + hash))
                    .map(ApiKeyRecord::decode);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private void cacheRecord(String hash, ApiKeyRecord record) {
        try {
            redis.opsForValue().set(CACHE_PREFIX + hash, record.encode(), CACHE_TTL);
        } catch (RuntimeException ignored) {
            // cache write failures do not block authentication
        }
    }

    private void evict(String hash) {
        try {
            redis.delete(CACHE_PREFIX + hash);
        } catch (RuntimeException ignored) {
            // the entry expires with its TTL anyway
        }
    }

    private void touchLastUsed(UUID keyId) {
        try {
            Boolean first = redis.opsForValue()
                    .setIfAbsent(LASTUSED_PREFIX + keyId, Instant.now().toString(), Duration.ofMinutes(1));
            if (Boolean.TRUE.equals(first)) {
                lookup.markUsedAsync(keyId);
            }
        } catch (RuntimeException ignored) {
            // last_used_at is asynchronous by design (FR-1.9)
        }
    }

    /**
     * Row projection of api_keys used by the authenticator. Only usable keys
     * (ACTIVE, inside expires_at) are ever cached, so the record only needs
     * the expiry to re-check the grace period on every cache hit.
     */
    public record ApiKeyRecord(UUID id, UUID organizationId, boolean secret, Instant expiresAt) {

        /** FR-1.8: null expires_at means the key never rotates out. */
        public boolean usable(Instant now) {
            return expiresAt == null || now.isBefore(expiresAt);
        }

        String encode() {
            return id + "|" + organizationId + "|" + secret + "|"
                    + (expiresAt == null ? 0 : expiresAt.toEpochMilli());
        }

        static ApiKeyRecord decode(String value) {
            String[] parts = value.split("\\|");
            long expiresAt = Long.parseLong(parts[3]);
            return new ApiKeyRecord(UUID.fromString(parts[0]), UUID.fromString(parts[1]),
                    Boolean.parseBoolean(parts[2]), expiresAt == 0 ? null : Instant.ofEpochMilli(expiresAt));
        }
    }

    /** Port to api_keys storage; implemented in the tenancy module. */
    public interface ApiKeyLookup {
        Optional<ApiKeyRecord> byHash(String hash);

        void markUsedAsync(UUID keyId);
    }
}
