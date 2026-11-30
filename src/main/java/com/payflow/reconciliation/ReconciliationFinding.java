package com.payflow.reconciliation;

import java.util.UUID;

/** FR-6.3: one stored finding with expected, actual and delta. */
public record ReconciliationFinding(String findingType, UUID walletId, UUID transactionId,
                                    long expected, long actual) {

    public long delta() {
        return actual - expected;
    }

    public static ReconciliationFinding balanceMismatch(UUID walletId, long expected,
                                                        long actual) {
        return new ReconciliationFinding("BALANCE_MISMATCH", walletId, null, expected, actual);
    }

    public static ReconciliationFinding negativeBalance(UUID walletId, long actual,
                                                        long expected) {
        return new ReconciliationFinding("NEGATIVE_BALANCE", walletId, null, expected, actual);
    }

    public static ReconciliationFinding unbalanced(UUID transactionId, long expected,
                                                   long actual) {
        return new ReconciliationFinding("UNBALANCED_TRANSACTION", null, transactionId,
                expected, actual);
    }
}
