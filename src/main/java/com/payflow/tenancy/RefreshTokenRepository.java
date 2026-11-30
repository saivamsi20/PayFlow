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

    @Modifying
    @Query("UPDATE RefreshToken t SET t.status = 'REVOKED' "
            + "WHERE t.userId = :userId AND t.familyId = :familyId")
    void revokeFamily(@Param("userId") UUID userId, @Param("familyId") UUID familyId);

    void deleteByExpiresAtBefore(java.time.Instant cutoff);
}
