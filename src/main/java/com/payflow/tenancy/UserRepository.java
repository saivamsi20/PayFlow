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

    /**
     * FR-1.3 user list: newest first, keyset-paginated within one organization.
     * Native with explicit CASTs (PostgreSQL cannot infer an untyped NULL bind).
     */
    @Query(value = """
            SELECT u.* FROM users u
            WHERE u.organization_id = :orgId
              AND (CAST(:cursorCreatedAt AS timestamptz) IS NULL OR (u.created_at < :cursorCreatedAt
                    OR (u.created_at = :cursorCreatedAt AND u.id < CAST(:cursorId AS uuid))))
            ORDER BY u.created_at DESC, u.id DESC
            """, nativeQuery = true)
    List<UserAccount> pageByOrg(@Param("orgId") UUID orgId,
                                @Param("cursorCreatedAt") Instant cursorCreatedAt,
                                @Param("cursorId") UUID cursorId,
                                Pageable pageable);
}
