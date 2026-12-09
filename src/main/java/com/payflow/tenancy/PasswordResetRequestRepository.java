package com.payflow.tenancy;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface PasswordResetRequestRepository extends JpaRepository<PasswordResetRequest, UUID> {

    Optional<PasswordResetRequest> findByTokenHash(String tokenHash);

    Optional<PasswordResetRequest> findFirstByUserIdAndUsedFalseOrderByCreatedAtDesc(UUID userId);

    /** Per-account throttle: how many requests this user spawned inside the window. */
    long countByUserIdAndCreatedAtAfter(UUID userId, Instant since);

    /** Only one live request per user: older unused requests are superseded. */
    @Modifying
    @Query("UPDATE PasswordResetRequest r SET r.used = true, r.usedAt = :now "
            + "WHERE r.userId = :userId AND r.used = false")
    void supersedeActive(@Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PasswordResetRequest r SET r.otpAttempts = r.otpAttempts + 1 WHERE r.id = :id")
    int bumpOtpAttempts(@Param("id") UUID id);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE PasswordResetRequest r SET r.otpVerified = true WHERE r.id = :id")
    void markOtpVerified(@Param("id") UUID id);

    /**
     * Email-path rotation: after a correct OTP a fresh 256-bit token is
     * minted and its hash replaces the link token's hash, so the client can
     * be handed a usable reset token without ever storing plaintext.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PasswordResetRequest r SET r.tokenHash = :tokenHash WHERE r.id = :id")
    void rotateTokenHash(@Param("id") UUID id, @Param("tokenHash") String tokenHash);

    /** Locks the request after too many wrong codes: even the right code stops working. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PasswordResetRequest r SET r.used = true, r.usedAt = :now "
            + "WHERE r.id = :id AND r.used = false")
    void lock(@Param("id") UUID id, @Param("now") Instant now);

    /**
     * Atomic single-use claim (same pattern as refresh-token rotation):
     * 1 when this call consumed the request, 0 when it was already used.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PasswordResetRequest r SET r.used = true, r.usedAt = :now "
            + "WHERE r.id = :id AND r.used = false")
    int claimForReset(@Param("id") UUID id, @Param("now") Instant now);

    void deleteByExpiresAtBefore(Instant cutoff);
}
