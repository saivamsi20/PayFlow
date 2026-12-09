package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.security.AuthHeaders;
import com.payflow.security.JwtService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Login and refresh-token rotation (FR-1.5): RS256 access JWT (15 min),
 * opaque 256-bit refresh token (7 days, stored only as SHA-256 hash),
 * single use, family revocation on reuse.
 *
 * A login starts a family; every rotation stays in the same family so a
 * replayed token revokes the whole chain, including the token issued by the
 * legitimate rotation. Revocation runs in its own committed transaction:
 * the 401 raised afterwards must not roll it back.
 */
@Service
public class AuthService {

    public static final Duration REFRESH_TTL = Duration.ofDays(7);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final JwtService jwtService;
    private final org.springframework.security.crypto.password.PasswordEncoder encoder =
            new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(12);
    private final TransactionTemplate tx;

    public AuthService(UserRepository users, RefreshTokenRepository refreshTokens,
                       JwtService jwtService, PlatformTransactionManager transactionManager) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.jwtService = jwtService;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public TokenPair login(String email, String password) {
        UserAccount user = users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                        "Invalid credentials"));
        if (!encoder.matches(password == null ? "" : password, user.getPasswordHash())) {
            throw new ApiProblemException(ErrorCode.UNAUTHENTICATED, "Invalid credentials");
        }
        return issue(user, UUID.randomUUID());       // a login starts a new family
    }

    public TokenPair refresh(String presentedRefreshToken) {
        String hash = AuthHeaders.sha256Hex(presentedRefreshToken);
        RefreshToken row = refreshTokens.findByTokenHash(hash)
                .orElseThrow(() -> new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                        "Unknown refresh token"));
        if (row.getStatus() != RefreshToken.Status.ACTIVE) {
            // Reuse of a rotated or logged-out token revokes the whole family (FR-1.5).
            revokeFamily(row.getUserId(), row.getFamilyId());
            throw new ApiProblemException(ErrorCode.REFRESH_TOKEN_REUSED,
                    "Refresh token reuse detected; token family revoked");
        }
        if (row.getExpiresAt().isBefore(Instant.now())) {
            throw new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                    "Refresh token is invalid or expired");
        }
        TokenPair rotated = tx.execute(status -> {
            // Atomic single use: a concurrent refresh of the same token claims 0 rows.
            if (refreshTokens.claimForRotation(hash) == 0) {
                return null;
            }
            UserAccount user = users.findById(row.getUserId())
                    .orElseThrow(() -> new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                            "User no longer exists"));
            return issue(user, row.getFamilyId());    // rotation stays in the family
        });
        if (rotated == null) {
            revokeFamily(row.getUserId(), row.getFamilyId());
            throw new ApiProblemException(ErrorCode.REFRESH_TOKEN_REUSED,
                    "Refresh token reuse detected; token family revoked");
        }
        return rotated;
    }

    public void logout(String presentedRefreshToken) {
        refreshTokens.findByTokenHash(AuthHeaders.sha256Hex(presentedRefreshToken))
                .ifPresent(row -> revokeFamily(row.getUserId(), row.getFamilyId()));
    }

    /** Own transaction, so the rejection that follows cannot roll the revocation back. */
    private void revokeFamily(UUID userId, UUID familyId) {
        TransactionTemplate requiresNew = new TransactionTemplate(tx.getTransactionManager());
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.executeWithoutResult(status -> refreshTokens.revokeFamily(userId, familyId));
    }

    private TokenPair issue(UserAccount user, UUID familyId) {
        String refresh = newRefreshToken();
        RefreshToken row = new RefreshToken(user.getId(), familyId,
                AuthHeaders.sha256Hex(refresh), Instant.now().plus(REFRESH_TTL));
        refreshTokens.save(row);
        String access = jwtService.issue(user.getId(), user.getOrganizationId(),
                user.getRole().name());
        // OpenAPI TokenResponse: token_type, access_token, expires_in,
        // refresh_token, refresh_expires_in (snake_case via the Jackson strategy)
        return new TokenPair(access, refresh, "Bearer", 900, (int) REFRESH_TTL.toSeconds());
    }

    private static String newRefreshToken() {
        byte[] bytes = new byte[32]; // 256 bits
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record TokenPair(String accessToken, String refreshToken, String tokenType,
                            int expiresIn, int refreshExpiresIn) {
    }
}
