package com.payflow.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FR-1.5: RS256 access token with sub/org/role claims; 15-minute TTL. */
class JwtServiceTest {

    private final JwtService jwtService = new JwtService("payflow-1", "", "");

    @Test
    void issueAndVerifyRoundTrip() {
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        String jwt = jwtService.issue(userId, orgId, "MERCHANT_ADMIN");

        Claims claims = jwtService.verify(jwt);
        assertThat(claims.getSubject()).isEqualTo(userId.toString());
        assertThat(claims.get("org", String.class)).isEqualTo(orgId.toString());
        assertThat(claims.get("role", String.class)).isEqualTo("MERCHANT_ADMIN");

        // kid header is present (PRD 7.4); verify with the SAME instance's key
        Jws<Claims> jws = Jwts.parser()
                .verifyWith(jwtService.publicKeyForTest())
                .build()
                .parseSignedClaims(jwt);
        assertThat(jws.getHeader().get("kid")).isEqualTo("payflow-1");
    }

    @Test
    void tamperedTokenIsRejected() {
        UUID orgId = UUID.randomUUID();
        String jwt = jwtService.issue(UUID.randomUUID(), orgId, "FINANCE_MANAGER");
        String tampered = jwt.substring(0, jwt.length() - 4) + "AAAA";
        assertThatThrownBy(() -> jwtService.verify(tampered))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class)
                .hasMessageContaining("Invalid or expired");
    }

    @Test
    void garbageIsRejected() {
        assertThatThrownBy(() -> jwtService.verify("not-a-jwt"))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class);
    }
}
