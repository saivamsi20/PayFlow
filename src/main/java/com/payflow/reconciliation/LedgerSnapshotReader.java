package com.payflow.reconciliation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * FR-6.2: reads cached_balance and SUM(CREDIT) - SUM(DEBIT) for one wallet
 * from the same snapshot inside a read-only REPEATABLE READ transaction.
 */
@Component
public class LedgerSnapshotReader {

    private final TransactionTemplate snapshotTx;
    private final JdbcTemplate jdbc;

    public LedgerSnapshotReader(PlatformTransactionManager transactionManager,
                                JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.snapshotTx = new TransactionTemplate(transactionManager);
        this.snapshotTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshotTx.setReadOnly(true);
    }

    public record Snapshot(long cachedBalance, long ledgerSum) {
    }

    public Snapshot read(java.util.UUID walletId) {
        return snapshotTx.execute(status -> {
            Long balance = jdbc.queryForObject(
                    "SELECT cached_balance FROM wallets WHERE id = ?", Long.class, walletId);
            Long sum = jdbc.queryForObject(
                    "SELECT COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount "
                            + "ELSE -amount END), 0) FROM ledger_entries WHERE wallet_id = ?",
                    Long.class, walletId);
            return new Snapshot(balance == null ? 0 : balance, sum == null ? 0 : sum);
        });
    }
}
