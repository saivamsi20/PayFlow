package com.payflow.ledger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FR-2.2 validation rules of the single posting path, and the balanced
 * posting behavior with balance updates (FR-2.5).
 */
class LedgerPostingServiceTest {

    private LedgerEntryRepository entries;
    private WalletRepository wallets;
    private LedgerPostingService service;
    private org.springframework.transaction.support.TransactionTemplate tx;

    private final UUID merchant = UUID.randomUUID();
    private Wallet feeWallet;
    private Wallet escrowWallet;
    private Wallet vendorWallet;
    private Wallet availableWallet;

    @BeforeEach
    void setUp() {
        entries = mock(LedgerEntryRepository.class);
        wallets = mock(WalletRepository.class);
        service = new LedgerPostingService(entries, wallets,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        when(entries.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(wallets.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // post() is tx-mandatory (FR-2.2/FR-3.9): run every call inside a template
        org.springframework.transaction.PlatformTransactionManager tm =
                mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(
                new org.springframework.transaction.support.SimpleTransactionStatus());
        tx = new org.springframework.transaction.support.TransactionTemplate(tm);

        feeWallet = new Wallet(merchant, Wallet.WalletType.PLATFORM_FEE, "INR");
        escrowWallet = new Wallet(merchant, Wallet.WalletType.ESCROW, "INR");
        vendorWallet = new Wallet(UUID.randomUUID(), Wallet.WalletType.AVAILABLE, "INR");
        availableWallet = new Wallet(merchant, Wallet.WalletType.AVAILABLE, "INR");
        when(wallets.findById(feeWallet.getId())).thenReturn(Optional.of(feeWallet));
        when(wallets.findById(escrowWallet.getId())).thenReturn(Optional.of(escrowWallet));
        when(wallets.findById(vendorWallet.getId())).thenReturn(Optional.of(vendorWallet));
        when(wallets.findById(availableWallet.getId())).thenReturn(Optional.of(availableWallet));
    }

    @Test
    void balancedCapturePostsAndUpdatesBalances() {
        var request = new LedgerPostingService.PostingRequest(
                UUID.randomUUID(), merchant, "INR", null, null, "idem-key-1234567890123",
                "CAPTURE", java.util.List.of(
                LedgerPostingService.Leg.external(LedgerPostingService.EXTERNAL_PAYER,
                        LedgerEntry.Direction.DEBIT, 100000),
                LedgerPostingService.Leg.of(feeWallet.getId(),
                        LedgerEntry.Direction.CREDIT, 2000),
                LedgerPostingService.Leg.of(vendorWallet.getId(),
                        LedgerEntry.Direction.CREDIT, 10000),
                LedgerPostingService.Leg.of(escrowWallet.getId(),
                        LedgerEntry.Direction.CREDIT, 88000)));

        assertThatCode(() -> tx.executeWithoutResult(s -> service.post(request))).doesNotThrowAnyException();
        assertThat(feeWallet.getCachedBalance()).isEqualTo(2000);
        assertThat(vendorWallet.getCachedBalance()).isEqualTo(10000);
        assertThat(escrowWallet.getCachedBalance()).isEqualTo(88000);
    }

    @Test
    void rejectsFewerThanTwoLegs() {
        var request = new LedgerPostingService.PostingRequest(
                UUID.randomUUID(), merchant, "INR", null, null, "k", "CAPTURE",
                java.util.List.of(LedgerPostingService.Leg.external(
                        LedgerPostingService.EXTERNAL_PAYER,
                        LedgerEntry.Direction.DEBIT, 100)));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> service.post(request)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 2");
    }

    @Test
    void rejectsZeroOrNegativeAmounts() {
        var request = new LedgerPostingService.PostingRequest(
                UUID.randomUUID(), merchant, "INR", null, null, "k", "CAPTURE",
                java.util.List.of(
                        LedgerPostingService.Leg.external(LedgerPostingService.EXTERNAL_PAYER,
                                LedgerEntry.Direction.DEBIT, 0),
                        LedgerPostingService.Leg.of(feeWallet.getId(),
                                LedgerEntry.Direction.CREDIT, 0)));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> service.post(request)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("> 0");
    }

    @Test
    void rejectsUnbalancedTransaction() {
        var request = new LedgerPostingService.PostingRequest(
                UUID.randomUUID(), merchant, "INR", null, null, "k", "CAPTURE",
                java.util.List.of(
                        LedgerPostingService.Leg.external(LedgerPostingService.EXTERNAL_PAYER,
                                LedgerEntry.Direction.DEBIT, 100000),
                        LedgerPostingService.Leg.of(feeWallet.getId(),
                                LedgerEntry.Direction.CREDIT, 99999)));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> service.post(request)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SUM(CREDIT) - SUM(DEBIT) must be 0");
    }

    @Test
    void rejectsCurrencyMismatchAgainstWallet() {
        Wallet usdWallet = new Wallet(merchant, Wallet.WalletType.PLATFORM_FEE, "USD");
        when(wallets.findById(usdWallet.getId())).thenReturn(Optional.of(usdWallet));
        var request = new LedgerPostingService.PostingRequest(
                UUID.randomUUID(), merchant, "INR", null, null, "k", "CAPTURE",
                java.util.List.of(
                        LedgerPostingService.Leg.external(LedgerPostingService.EXTERNAL_PAYER,
                                LedgerEntry.Direction.DEBIT, 100),
                        LedgerPostingService.Leg.of(usdWallet.getId(),
                                LedgerEntry.Direction.CREDIT, 100)));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> service.post(request)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("currency");
    }

    @Test
    void rejectsUnsupportedCurrency() {
        var request = new LedgerPostingService.PostingRequest(
                UUID.randomUUID(), merchant, "EUR", null, null, "k", "CAPTURE",
                java.util.List.of(
                        LedgerPostingService.Leg.external(LedgerPostingService.EXTERNAL_PAYER,
                                LedgerEntry.Direction.DEBIT, 100),
                        LedgerPostingService.Leg.of(feeWallet.getId(),
                                LedgerEntry.Direction.CREDIT, 100)));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> service.post(request)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EUR");
    }

    @Test
    void mirrorTransferSettlementIsBalanced() {
        escrowWallet.credit(88000);
        var request = new LedgerPostingService.PostingRequest(
                UUID.randomUUID(), merchant, "INR", null, null, "k", "SETTLE",
                java.util.List.of(
                        LedgerPostingService.Leg.of(escrowWallet.getId(),
                                LedgerEntry.Direction.DEBIT, 88000),
                        LedgerPostingService.Leg.of(availableWallet.getId(),
                                LedgerEntry.Direction.CREDIT, 88000)));
        assertThatCode(() -> tx.executeWithoutResult(s -> service.post(request))).doesNotThrowAnyException();
        assertThat(escrowWallet.getCachedBalance()).isZero();
        assertThat(availableWallet.getCachedBalance()).isEqualTo(88000);
    }
}
