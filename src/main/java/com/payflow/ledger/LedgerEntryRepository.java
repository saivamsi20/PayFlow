package com.payflow.ledger;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    List<LedgerEntry> findByTransactionId(UUID transactionId);

    List<LedgerEntry> findByPaymentIntentIdOrderByCreatedAtAscIdAsc(UUID paymentIntentId);

    /** Keyset pagination for the ledger viewer (FR-2.6). */
    @Query("""
            SELECT e FROM LedgerEntry e
            WHERE e.walletId = :walletId
              AND (:from IS NULL OR e.createdAt >= :from)
              AND (:to IS NULL OR e.createdAt < :to)
              AND (:intentId IS NULL OR e.paymentIntentId = :intentId)
              AND (:cursorCreatedAt IS NULL OR (e.createdAt < :cursorCreatedAt
                    OR (e.createdAt = :cursorCreatedAt AND e.id < :cursorId)))
            ORDER BY e.createdAt DESC, e.id DESC
            """)
    List<LedgerEntry> pageByWallet(
            @Param("walletId") UUID walletId,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("intentId") UUID intentId,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            Pageable pageable);

    Optional<LedgerEntry> findFirstByWalletIdOrderByIdDesc(UUID walletId);
}
