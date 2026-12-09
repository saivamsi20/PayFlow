package com.payflow.tenancy;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    List<RefreshToken> findByUserIdAndFamilyId(UUID userId, UUID familyId);

    /**
     * Single-use claim (FR-1.5): 1 when this call consumed the ACTIVE token,
     * 0 when a concurrent refresh already did. Native SQL because the status
     * literals are enum values and the update must be a single statement.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE refresh_tokens SET status = 'USED' "
            + "WHERE token_hash = :tokenHash AND status = 'ACTIVE'", nativeQuery = true)
    int claimForRotation(@Param("tokenHash") String tokenHash);

    /** Revokes every token of the family: the rotated one, its successors and its ancestors. */
    @Modifying
    @Query(value = "UPDATE refresh_tokens SET status = 'REVOKED' "
            + "WHERE user_id = :userId AND family_id = :familyId", nativeQuery = true)
    void revokeFamily(@Param("userId") UUID userId, @Param("familyId") UUID familyId);

    /** FR-1.6: a password change signs out every session of the user. */
    @Modifying
    @Query(value = "UPDATE refresh_tokens SET status = 'REVOKED' "
            + "WHERE user_id = :userId AND status = 'ACTIVE'", nativeQuery = true)
    void revokeAllForUser(@Param("userId") UUID userId);

    void deleteByExpiresAtBefore(java.time.Instant cutoff);
}
