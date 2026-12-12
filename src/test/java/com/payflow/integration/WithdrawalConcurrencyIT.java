package com.payflow.integration;

import com.payflow.idempotency.OptimisticRetryExecutor;
import com.payflow.idempotency.WalletLockManager;
import com.payflow.ledger.LedgerEntry;
import com.payflow.ledger.LedgerPostingService;
import com.payflow.ledger.WalletRepository;
import com.payflow.ledger.WithdrawalService;
import com.payflow.tenancy.OnboardingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * E4 and K4: parallel withdrawals against one wallet. Locks serialize the
 * requests; no negative balance ever appears; the sum of successful
 * withdrawals matches the balance decrease.
 */
class WithdrawalConcurrencyIT extends IntegrationTestBase {

    @Autowired OnboardingService onboarding;
    @Autowired WithdrawalService withdrawals;
    @Autowired WalletRepository wallets;
    @Autowired WalletLockManager lockManager;
    @Autowired OptimisticRetryExecutor retry;
    @Autowired JdbcTemplate jdbc;
    @Autowired LedgerPostingService posting;
    @Autowired PlatformTransactionManager transactionManager;

    /**
     * Seeds the AVAILABLE wallet through the real posting path (FR-2.2):
     * an EXTERNAL_PAYER leg funds the wallet, so cached_balance and the
     * ledger sum stay equal (FR-2.5). A raw cached_balance UPDATE would
     * break that invariant and the reconciliation job would flag the
     * wallet as BALANCE_MISMATCH during ReconciliationIT (FR-6).
     */
    private UUID seedAvailable(UUID org, long amount) {
        UUID available = wallets.findByOrganizationIdAndTypeAndCurrency(
                org, com.payflow.ledger.Wallet.WalletType.AVAILABLE, "INR").orElseThrow().getId();
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                posting.post(new LedgerPostingService.PostingRequest(
                        UUID.randomUUID(), org, "INR", null, null,
                        "seed-" + UUID.randomUUID(), "CAPTURE",
                        List.of(
                                LedgerPostingService.Leg.of(available,
                                        LedgerEntry.Direction.CREDIT, amount),
                                LedgerPostingService.Leg.external(
                                        LedgerPostingService.EXTERNAL_PAYER,
                                        LedgerEntry.Direction.DEBIT, amount)))));
        return available;
    }

    @Test
    void twoParallelWithdrawalsOf800Against1000ProduceOne200AndOne422() {
        var org = onboarding.onboard("Acme E4", "acme-e4@example.com",
                "merchant-password-12", null).organizationId();
        UUID available = seedAvailable(org, 1000);

        AtomicInteger successes = new AtomicInteger();
        AtomicInteger insufficient = new AtomicInteger();
        List<Callable<Void>> tasks = List.of(
                () -> {
                    try {
                        withdrawals.withdraw(org, available, 800, "INR",
                                "idem-e4-" + UUID.randomUUID().toString().substring(0, 20));
                        successes.incrementAndGet();
                    } catch (com.payflow.common.error.ApiProblemException e) {
                        if (e.code() == com.payflow.common.error.ErrorCode.INSUFFICIENT_BALANCE) {
                            insufficient.incrementAndGet();
                        }
                    }
                    return null;
                },
                () -> {
                    try {
                        withdrawals.withdraw(org, available, 800, "INR",
                                "idem-e4-" + UUID.randomUUID().toString().substring(0, 20));
                        successes.incrementAndGet();
                    } catch (com.payflow.common.error.ApiProblemException e) {
                        if (e.code() == com.payflow.common.error.ErrorCode.INSUFFICIENT_BALANCE) {
                            insufficient.incrementAndGet();
                        }
                    }
                    return null;
                });
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            pool.invokeAll(tasks);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pool.shutdown();

        assertThat(successes.get()).isEqualTo(1);
        assertThat(insufficient.get()).isEqualTo(1);
        assertThat(wallets.findById(available).orElseThrow().getCachedBalance()).isEqualTo(200);
        Long minBalance = jdbc.queryForObject(
                "SELECT MIN(cached_balance) FROM wallets", Long.class);
        assertThat(minBalance).isGreaterThanOrEqualTo(0);
    }

    @Test
    void fiftyConcurrentWithdrawalsNeverGoNegative() {
        var org = onboarding.onboard("Acme K4", "acme-k4@example.com",
                "merchant-password-12", null).organizationId();
        UUID available = seedAvailable(org, 500);

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        List<Callable<Void>> tasks = IntStream.range(0, 50).<Callable<Void>>mapToObj(i ->
                () -> {
                    try {
                        withdrawals.withdraw(org, available, 10, "INR",
                                "idem-k4-" + UUID.randomUUID().toString().substring(0, 20));
                        successes.incrementAndGet();
                    } catch (com.payflow.common.error.ApiProblemException e) {
                        if (e.code() == com.payflow.common.error.ErrorCode.INSUFFICIENT_BALANCE) {
                            rejected.incrementAndGet();
                        }
                    }
                    return null;
                }).toList();
        try {
            pool.invokeAll(tasks);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pool.shutdown();

        assertThat(successes.get() + rejected.get()).isEqualTo(50);
        assertThat(successes.get()).isEqualTo(50);
        assertThat(wallets.findById(available).orElseThrow().getCachedBalance()).isZero();
    }
}
