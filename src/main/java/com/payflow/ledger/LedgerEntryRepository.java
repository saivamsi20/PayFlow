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

    /**
     * Keyset pagination for the ledger viewer (FR-2.6). Native with explicit
     * CASTs: nullable filter/keyset parameters must be typed server-side
     * (PostgreSQL cannot infer an untyped NULL bind), so the
     * ":param IS NULL OR ..." pattern needs CAST(? AS timestamptz/uuid).
     */
    @Query(value = """
            SELECT e.* FROM ledger_entries e
            WHERE e.wallet_id = :walletId
              AND (CAST(:from AS timestamptz) IS NULL OR e.created_at >= :from)
              AND (CAST(:to AS timestamptz) IS NULL OR e.created_at < :to)
              AND (CAST(:intentId AS uuid) IS NULL OR e.payment_intent_id = :intentId)
              AND (CAST(:cursorCreatedAt AS timestamptz) IS NULL OR (e.created_at < :cursorCreatedAt
                    OR (e.created_at = :cursorCreatedAt AND e.id < CAST(:cursorId AS uuid))))
            ORDER BY e.created_at DESC, e.id DESC
            """, nativeQuery = true)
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
