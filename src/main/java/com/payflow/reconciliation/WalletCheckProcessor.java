package com.payflow.reconciliation;

import org.springframework.batch.item.ItemProcessor;

/**
 * FR-6.2: BALANCE_MISMATCH when cached_balance differs from the ledger
 * sum; NEGATIVE_BALANCE when cached_balance < 0.
 */
public class WalletCheckProcessor implements ItemProcessor<ReconciliationJobConfig.WalletRow,
        ReconciliationFinding> {

    private final LedgerSnapshotReader snapshots;

    public WalletCheckProcessor(LedgerSnapshotReader snapshots) {
        this.snapshots = snapshots;
    }

    @Override
    public ReconciliationFinding process(ReconciliationJobConfig.WalletRow row) {
        LedgerSnapshotReader.Snapshot snapshot = snapshots.read(row.walletId());
        if (snapshot.cachedBalance() < 0) {
            return ReconciliationFinding.negativeBalance(row.walletId(),
                    snapshot.cachedBalance(), snapshot.ledgerSum());
        }
        if (snapshot.cachedBalance() != snapshot.ledgerSum()) {
            return ReconciliationFinding.balanceMismatch(row.walletId(),
                    snapshot.ledgerSum(), snapshot.cachedBalance());
        }
        return null;
    }
}
