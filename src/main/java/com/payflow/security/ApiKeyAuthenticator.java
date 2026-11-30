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
 * key -> organization/type for 60 s; revocation evicts synchronously
 * (FR-1.9). last_used_at updates asynchronously at most once per minute.
 * The Redis auth cache is best effort: on any Redis problem the DB lookup
 * stays authoritative and authentication still works.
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
        ApiKeyRecord record = cachedRecord(hash)
                .or(() -> lookup.byHash(hash).map(r -> {
                    cacheRecord(hash, r);
                    return r;
                }))
                .orElseThrow(() -> new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                        "Unknown or revoked API key"));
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

    /** Row projection of api_keys used by the authenticator. */
    public record ApiKeyRecord(UUID id, UUID organizationId, boolean secret, boolean active) {

        String encode() {
            return id + "|" + organizationId + "|" + secret + "|" + active;
        }

        static ApiKeyRecord decode(String value) {
            String[] parts = value.split("\\|");
            return new ApiKeyRecord(UUID.fromString(parts[0]), UUID.fromString(parts[1]),
                    Boolean.parseBoolean(parts[2]), Boolean.parseBoolean(parts[3]));
        }
    }

    /** Port to api_keys storage; implemented in the tenancy module. */
    public interface ApiKeyLookup {
        Optional<ApiKeyRecord> byHash(String hash);

        void markUsedAsync(UUID keyId);
    }
}
