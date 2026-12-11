package com.payflow.integration;

import com.payflow.ledger.LedgerEntry;
import com.payflow.ledger.LedgerEntryRepository;
import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.payment.PaymentIntent;
import com.payflow.payment.PaymentIntentService;
import com.payflow.payment.SplitRuleService;
import com.payflow.tenancy.OnboardingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stories 2-4 at the service level: capture with split routing, escrow
 * release, and compensating refunds — with real PostgreSQL.
 */
class SplitPaymentFlowIT extends IntegrationTestBase {

    @Autowired OnboardingService onboarding;
    @Autowired SplitRuleService splitRules;
    @Autowired PaymentIntentService payments;
    @Autowired WalletRepository wallets;
    @Autowired LedgerEntryRepository ledger;

    @Test
    void captureSettleAndRefundKeepTheLedgerBalanced() {
        var merchant = onboarding.onboard("Acme Retail IT", "acme-it@example.com",
                "merchant-password-12", null).organizationId();
        var vendor = onboarding.onboard("Vendor One IT", "vendor-it@example.com",
                "vendor-password-123", merchant).organizationId();

        // Custom INR rule set: fee 200, vendor 1000, escrow 8800 (Section 5 data)
        UUID escrowWalletId = wallets.findByOrganizationIdAndTypeAndCurrency(
                merchant, Wallet.WalletType.ESCROW, "INR").orElseThrow().getId();
        UUID vendorWalletId = wallets.findByOrganizationIdAndTypeAndCurrency(
                vendor, Wallet.WalletType.AVAILABLE, "INR").orElseThrow().getId();
        splitRules.replace(merchant, com.payflow.tenancy.Role.MERCHANT_ADMIN, null, "INR",
                List.of(
                        new SplitRuleService.RuleInput("PLATFORM_FEE", null, null,
                                "PERCENTAGE", 200, null, 1),
                        new SplitRuleService.RuleInput("AVAILABLE", vendorWalletId, vendor,
                                "PERCENTAGE", 1000, null, 2),
                        new SplitRuleService.RuleInput("ESCROW", escrowWalletId, null,
                                "PERCENTAGE", 8800, null, 3)));

        // Create -> authorize -> capture (Story 2)
        PaymentIntent intent = payments.create(merchant, 100000, "INR", null,
                "idem-it-" + UUID.randomUUID().toString().substring(0, 20));
        assertThat(intent.getState()).isEqualTo(PaymentIntent.State.CREATED);
        payments.authorize(merchant, intent.getId(), "pm_test_approve",
                "idem-au-" + UUID.randomUUID().toString().substring(0, 20));

        PaymentIntent captured = payments.capture(merchant, intent.getId(),
                "idem-ca-" + UUID.randomUUID().toString().substring(0, 20));
        assertThat(captured.getState()).isEqualTo(PaymentIntent.State.CAPTURED);
        assertThat(captured.getEscrowAmount()).isEqualTo(88000);

        List<LedgerEntry> captureLegs = ledger
                .findByPaymentIntentIdOrderByCreatedAtAscIdAsc(intent.getId());
        assertThat(captureLegs).hasSize(4);
        long signed = captureLegs.stream().mapToLong(LedgerEntry::signedAmount).sum();
        assertThat(signed).isZero();
        assertThat(wallets.findById(escrowWalletId).orElseThrow().getCachedBalance())
                .isEqualTo(88000);

        // Settle releases escrow (Story 3)
        PaymentIntent settled = payments.settle(merchant, intent.getId(),
                "idem-se-" + UUID.randomUUID().toString().substring(0, 20));
        assertThat(settled.getState()).isEqualTo(PaymentIntent.State.SETTLED);
        assertThat(wallets.findById(escrowWalletId).orElseThrow().getCachedBalance()).isZero();
        UUID availableId = wallets.findByOrganizationIdAndTypeAndCurrency(
                merchant, Wallet.WalletType.AVAILABLE, "INR").orElseThrow().getId();
        assertThat(wallets.findById(availableId).orElseThrow().getCachedBalance())
                .isEqualTo(88000);

        // Refund after settlement reverses from AVAILABLE (Story 4)
        PaymentIntent refunded = payments.refund(merchant, intent.getId(),
                "idem-re-" + UUID.randomUUID().toString().substring(0, 20));
        assertThat(refunded.getState()).isEqualTo(PaymentIntent.State.REFUNDED);
        assertThat(wallets.findById(availableId).orElseThrow().getCachedBalance()).isZero();

        List<LedgerEntry> all = ledger
                .findByPaymentIntentIdOrderByCreatedAtAscIdAsc(intent.getId());
        assertThat(all.stream().mapToLong(LedgerEntry::signedAmount).sum()).isZero();
        // rows without a reversal marker: 4 capture legs + 2 settle legs
        // (escrow debit + available credit); the refund rows all reference
        // the capture transaction via reverses_transaction_id
        assertThat(all.stream().filter(e -> e.getReversesTransactionId() == null).count())
                .isEqualTo(6);
    }

    @Test
    void refundBeforeSettlementReversesFromEscrow() {
        var merchant = onboarding.onboard("Acme Refund IT", "acme-refund@example.com",
                "merchant-password-12", null).organizationId();
        var vendor = onboarding.onboard("Vendor Refund IT", "vendor-refund@example.com",
                "vendor-password-123", merchant).organizationId();
        UUID escrowWalletId = wallets.findByOrganizationIdAndTypeAndCurrency(
                merchant, Wallet.WalletType.ESCROW, "INR").orElseThrow().getId();
        UUID vendorWalletId = wallets.findByOrganizationIdAndTypeAndCurrency(
                vendor, Wallet.WalletType.AVAILABLE, "INR").orElseThrow().getId();
        splitRules.replace(merchant, com.payflow.tenancy.Role.MERCHANT_ADMIN, null, "INR",
                List.of(
                        new SplitRuleService.RuleInput("PLATFORM_FEE", null, null,
                                "PERCENTAGE", 200, null, 1),
                        new SplitRuleService.RuleInput("AVAILABLE", vendorWalletId, vendor,
                                "PERCENTAGE", 1000, null, 2),
                        new SplitRuleService.RuleInput("ESCROW", escrowWalletId, null,
                                "PERCENTAGE", 8800, null, 3)));

        PaymentIntent intent = payments.create(merchant, 100000, "INR", null,
                "idem-rb-" + UUID.randomUUID().toString().substring(0, 20));
        payments.authorize(merchant, intent.getId(), "pm_test_approve",
                "idem-rba-" + UUID.randomUUID().toString().substring(0, 20));
        payments.capture(merchant, intent.getId(),
                "idem-rbc-" + UUID.randomUUID().toString().substring(0, 20));
        PaymentIntent refunded = payments.refund(merchant, intent.getId(),
                "idem-rbr-" + UUID.randomUUID().toString().substring(0, 20));

        assertThat(refunded.getState()).isEqualTo(PaymentIntent.State.REFUNDED);
        assertThat(wallets.findById(escrowWalletId).orElseThrow().getCachedBalance()).isZero();
    }

    @Test
    void secondCaptureIsRejectedWithZeroNewRows() {
        var merchant = onboarding.onboard("Acme Guard IT", "acme-guard@example.com",
                "merchant-password-12", null).organizationId();
        PaymentIntent intent = payments.create(merchant, 50000, "INR", null,
                "idem-g-" + UUID.randomUUID().toString().substring(0, 20));
        payments.authorize(merchant, intent.getId(), "pm_test_approve",
                "idem-ga-" + UUID.randomUUID().toString().substring(0, 20));
        payments.capture(merchant, intent.getId(),
                "idem-gc-" + UUID.randomUUID().toString().substring(0, 20));

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        payments.capture(merchant, intent.getId(),
                                "idem-gc2-" + UUID.randomUUID().toString().substring(0, 20)))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class)
                .hasMessageContaining("CAPTURED");
        List<LedgerEntry> legs = ledger
                .findByPaymentIntentIdOrderByCreatedAtAscIdAsc(intent.getId());
        // default rule set (PLATFORM_FEE 200 bps + ESCROW 9800 bps) makes
        // 3 capture legs: external payer debit + fee credit + escrow credit
        assertThat(legs).hasSize(3);
    }
}
