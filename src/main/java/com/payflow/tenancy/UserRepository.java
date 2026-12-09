package com.payflow.tenancy;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<UserAccount, UUID> {

    Optional<UserAccount> findByEmailIgnoreCase(String email);

    boolean existsByRole(Role role);

    /** FR-1.3 user list: newest first, keyset-paginated within one organization. */
    @Query("""
            SELECT u FROM UserAccount u
            WHERE u.organizationId = :orgId
              AND (:cursorCreatedAt IS NULL OR (u.createdAt < :cursorCreatedAt
                    OR (u.createdAt = :cursorCreatedAt AND u.id < :cursorId)))
            ORDER BY u.createdAt DESC, u.id DESC
            """)
    List<UserAccount> pageByOrg(@Param("orgId") UUID orgId,
                                @Param("cursorCreatedAt") Instant cursorCreatedAt,
                                @Param("cursorId") UUID cursorId,
                                Pageable pageable);
}
