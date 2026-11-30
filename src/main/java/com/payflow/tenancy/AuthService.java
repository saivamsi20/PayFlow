package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.security.AuthHeaders;
import com.payflow.security.JwtService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Login and refresh-token rotation (FR-1.5): RS256 access JWT (15 min),
 * opaque 256-bit refresh token (7 days, stored only as SHA-256 hash),
 * single use, family revocation on reuse.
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

    public AuthService(UserRepository users, RefreshTokenRepository refreshTokens,
                       JwtService jwtService) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.jwtService = jwtService;
    }

    public TokenPair login(String email, String password) {
        UserAccount user = users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                        "Invalid credentials"));
        if (!encoder.matches(password == null ? "" : password, user.getPasswordHash())) {
            throw new ApiProblemException(ErrorCode.UNAUTHENTICATED, "Invalid credentials");
        }
        return issue(user);
    }

    @Transactional
    public TokenPair refresh(String presentedRefreshToken) {
        String hash = AuthHeaders.sha256Hex(presentedRefreshToken);
        RefreshToken row = refreshTokens.findByTokenHash(hash)
                .orElseThrow(() -> new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                        "Unknown refresh token"));
        if (row.getStatus() != RefreshToken.Status.ACTIVE
                || row.getExpiresAt().isBefore(Instant.now())) {
            // Reuse of a rotated token revokes the whole family (FR-1.5).
            refreshTokens.revokeFamily(row.getUserId(), row.getFamilyId());
            throw new ApiProblemException(ErrorCode.REFRESH_TOKEN_REUSED,
                    "Refresh token reuse detected; token family revoked");
        }
        UserAccount user = users.findById(row.getUserId())
                .orElseThrow(() -> new ApiProblemException(ErrorCode.UNAUTHENTICATED,
                        "User no longer exists"));
        row.markUsed();
        return issue(user);
    }

    @Transactional
    public void logout(String presentedRefreshToken) {
        refreshTokens.findByTokenHash(AuthHeaders.sha256Hex(presentedRefreshToken))
                .ifPresent(row -> refreshTokens.revokeFamily(row.getUserId(), row.getFamilyId()));
    }

    private TokenPair issue(UserAccount user) {
        String refresh = newRefreshToken();
        UUID familyId = UUID.randomUUID();
        RefreshToken row = new RefreshToken(user.getId(), familyId,
                AuthHeaders.sha256Hex(refresh), Instant.now().plus(REFRESH_TTL));
        refreshTokens.save(row);
        String access = jwtService.issue(user.getId(), user.getOrganizationId(),
                user.getRole().name());
        return new TokenPair(access, refresh, "Bearer", 900);
    }

    private static String newRefreshToken() {
        byte[] bytes = new byte[32]; // 256 bits
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record TokenPair(String accessToken, String refreshToken, String tokenType,
                            int expiresIn) {
    }
}
