package com.payflow.ledger;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.idempotency.OptimisticRetryExecutor;
import com.payflow.idempotency.WalletLockManager;
import com.payflow.outbox.OutboxService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FR-2.7: withdrawals from an AVAILABLE wallet. The wallet lock is
 * acquired before the transaction opens (FR-4.6), the posting and the
 * outbox row commit atomically (FR-3.9), and an amount above the balance
 * writes nothing (FR-2.7).
 */
@Service
public class WithdrawalService {

    private final WalletRepository wallets;
    private final LedgerPostingService posting;
    private final OutboxService outbox;
    private final WalletLockManager lockManager;
    private final OptimisticRetryExecutor retry;
    private final TransactionTemplate tx;

    public WithdrawalService(WalletRepository wallets, LedgerPostingService posting,
                             OutboxService outbox, WalletLockManager lockManager,
                             OptimisticRetryExecutor retry,
                             PlatformTransactionManager transactionManager) {
        this.wallets = wallets;
        this.posting = posting;
        this.outbox = outbox;
        this.lockManager = lockManager;
        this.retry = retry;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setTimeout(5);   // FR-4.8: below the 10 s lock lease
    }

    public Result withdraw(UUID organizationId, UUID walletId, long amount, String currency,
                           String idempotencyKey) {
        Wallet wallet = wallets.findByIdAndOrganizationId(walletId, organizationId)
                .orElseThrow(ApiProblemException::notFound);
        if (wallet.getType() != Wallet.WalletType.AVAILABLE) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "Withdrawals work only on an AVAILABLE wallet");
        }
        if (!wallet.getCurrency().equals(currency)) {
            throw new ApiProblemException(ErrorCode.CURRENCY_MISMATCH,
                    "Withdrawal currency differs from the wallet currency");
        }
        try (WalletLockManager.LockedWallets ignored = lockManager.lockAll(List.of(walletId))) {
            return retry.execute(() -> tx.execute(status -> {
                Wallet w = wallets.findById(walletId)
                        .orElseThrow(() -> new IllegalStateException("Wallet vanished"));
                if (w.getCachedBalance() < amount) {
                    throw new ApiProblemException(ErrorCode.INSUFFICIENT_BALANCE,
                            "Wallet balance is below the withdrawal amount",
                            Map.of("short_wallet_ids", List.of(w.getId().toString())));
                }
                UUID transactionId = UUID.randomUUID();
                posting.post(new LedgerPostingService.PostingRequest(
                        transactionId, organizationId, currency, null, null,
                        idempotencyKey, "WITHDRAWAL",
                        List.of(
                                LedgerPostingService.Leg.of(walletId,
                                        LedgerEntry.Direction.DEBIT, amount),
                                LedgerPostingService.Leg.external(
                                        LedgerPostingService.EXTERNAL_PAYOUT,
                                        LedgerEntry.Direction.CREDIT, amount))));
                outbox.append(OutboxService.WALLET_WITHDRAWAL_COMPLETED, walletId,
                        organizationId,
                        com.payflow.common.json.Json.write(Map.of(
                                "walletId", walletId.toString(),
                                "amount", amount,
                                "currency", currency,
                                "transactionId", transactionId.toString())));
                // posting.post already applied the debit to w.cachedBalance
                // (same persistence context, same managed entity), so
                // w.getCachedBalance() is the post-withdrawal balance;
                // subtracting amount again would double-count it.
                return new Result(transactionId, amount, currency,
                        w.getCachedBalance(), java.time.Instant.now());
            }));
        }
    }

    public record Result(UUID transactionId, long amount, String currency, long balanceAfter,
                         java.time.Instant createdAt) {
    }
}
