package com.payflow.security;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

/**
 * RS256 access JWT with kid header, 15-minute TTL, claims sub / org / role
 * (FR-1.5, PRD 7.4). Keys come from the environment; when absent (dev and
 * unit tests only) an ephemeral keypair is generated with a loud warning.
 */
@Service
public class JwtService {

    public static final Duration ACCESS_TTL = Duration.ofMinutes(15);
    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    private final String kid;
    private final RSAPrivateKey privateKey;
    private final RSAPublicKey publicKey;

    public JwtService(@Value("${payflow.jwt.kid}") String kid,
                      @Value("${payflow.jwt.private-key}") String privateKeyPem,
                      @Value("${payflow.jwt.public-key}") String publicKeyPem,
                      Environment environment) {
        this.kid = kid;
        boolean noKeys = privateKeyPem.isBlank() && publicKeyPem.isBlank();
        boolean localProfile = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(profile -> profile.equals("dev") || profile.equals("test"));
        if (noKeys && localProfile) {
            log.warn("Generating an ephemeral JWT keypair for the explicit {} profile; tokens "
                    + "will not survive restart", String.join(",", environment.getActiveProfiles()));
            var pair = Jwts.SIG.RS256.keyPair().build();
            this.privateKey = (RSAPrivateKey) pair.getPrivate();
            this.publicKey = (RSAPublicKey) pair.getPublic();
        } else if (noKeys) {
            throw new IllegalStateException(
                    "PAYFLOW_JWT_PRIVATE_KEY and PAYFLOW_JWT_PUBLIC_KEY are required "
                            + "outside dev/test profiles");
        } else if (privateKeyPem.isBlank() || publicKeyPem.isBlank()) {
            throw new IllegalStateException(
                    "PAYFLOW_JWT_PRIVATE_KEY and PAYFLOW_JWT_PUBLIC_KEY must both be configured");
        } else {
            this.privateKey = loadPrivate(privateKeyPem);
            this.publicKey = loadPublic(publicKeyPem);
        }
    }

    public String issue(UUID userId, UUID organizationId, String role) {
        Instant now = Instant.now();
        return Jwts.builder()
                .header().keyId(kid).and()
                .subject(userId.toString())
                .claims(Map.of("org", organizationId.toString(), "role", role))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ACCESS_TTL)))
                .signWith(privateKey)
                .compact();
    }

    /** Returns (sub, org, role) or throws UNAUTHENTICATED. */
    public Claims verify(String jwt) {
        try {
            return Jwts.parser().verifyWith(publicKey).build()
                    .parseSignedClaims(jwt).getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            throw new ApiProblemException(ErrorCode.UNAUTHENTICATED, "Invalid or expired access token");
        }
    }

    /** Test and infrastructure accessor for signature verification. */
    public RSAPublicKey publicKeyForTest() {
        return publicKey;
    }

    private static RSAPrivateKey loadPrivate(String pem) {
        try {
            String body = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
            var spec = new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body));
            return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(spec);
        } catch (Exception e) {
            throw new IllegalStateException("Invalid PAYFLOW_JWT_PRIVATE_KEY", e);
        }
    }

    private static RSAPublicKey loadPublic(String pem) {
        try {
            String body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", "");
            var spec = new X509EncodedKeySpec(Base64.getDecoder().decode(body));
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
        } catch (Exception e) {
            throw new IllegalStateException("Invalid PAYFLOW_JWT_PUBLIC_KEY", e);
        }
    }
}
