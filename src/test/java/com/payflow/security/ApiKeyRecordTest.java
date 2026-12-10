package com.payflow.security;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** FR-1.8: cached key records carry expires_at so a rotated key stops at its grace period. */
class ApiKeyRecordTest {

    @Test
    void recordWithoutExpiryRoundTripsAndStaysUsable() {
        ApiKeyAuthenticator.ApiKeyRecord record = new ApiKeyAuthenticator.ApiKeyRecord(
                UUID.randomUUID(), UUID.randomUUID(), true, null);

        ApiKeyAuthenticator.ApiKeyRecord decoded = ApiKeyAuthenticator.ApiKeyRecord.decode(record.encode());

        assertThat(decoded).isEqualTo(record);
        assertThat(decoded.usable(Instant.now())).isTrue();
        assertThat(decoded.usable(Instant.parse("2999-01-01T00:00:00Z"))).isTrue();
    }

    @Test
    void recordWithExpiryStopsBeingUsableWhenTheGracePeriodEnds() {
        Instant expiresAt = Instant.parse("2026-12-02T12:00:00Z");
        ApiKeyAuthenticator.ApiKeyRecord record = new ApiKeyAuthenticator.ApiKeyRecord(
                UUID.randomUUID(), UUID.randomUUID(), false, expiresAt);

        ApiKeyAuthenticator.ApiKeyRecord decoded = ApiKeyAuthenticator.ApiKeyRecord.decode(record.encode());

        assertThat(decoded).isEqualTo(record);
        assertThat(decoded.usable(expiresAt.minusSeconds(1))).isTrue();
        assertThat(decoded.usable(expiresAt)).isFalse();
        assertThat(decoded.usable(expiresAt.plusSeconds(24 * 3600))).isFalse();
    }
}
