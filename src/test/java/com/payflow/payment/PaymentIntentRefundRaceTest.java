package com.payflow.payment;

import com.payflow.ledger.LedgerEntry;
import com.payflow.ledger.Wallet;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentIntentRefundRaceTest {

    @Test
    void refundSourceIsDerivedFromTheStateReloadedAfterWalletLocks() {
        UUID organizationId = UUID.randomUUID();
        PaymentIntent intent = new PaymentIntent(
                organizationId, 100, "USD", null, "{}", "refund-key");
        UUID captureId = UUID.randomUUID();
        intent.markCaptured(captureId, 60);
        Wallet escrow = new Wallet(organizationId, Wallet.WalletType.ESCROW, "USD");
        Wallet available = new Wallet(organizationId, Wallet.WalletType.AVAILABLE, "USD");
        Wallet platformFee = new Wallet(organizationId, Wallet.WalletType.PLATFORM_FEE, "USD");
        List<LedgerEntry> captureLegs = List.of(
                credit(captureId, organizationId, escrow.getId(), 60),
                credit(captureId, organizationId, platformFee.getId(), 40));

        assertThat(PaymentIntentService.refundDebits(
                intent, captureLegs, escrow, available))
                .containsEntry(escrow.getId(), 60L)
                .containsEntry(platformFee.getId(), 40L)
                .doesNotContainKey(available.getId());

        intent.transitionTo(PaymentIntent.State.SETTLED);
        assertThat(PaymentIntentService.refundDebits(
                intent, captureLegs, escrow, available))
                .containsEntry(available.getId(), 60L)
                .containsEntry(platformFee.getId(), 40L)
                .doesNotContainKey(escrow.getId());
    }

    private static LedgerEntry credit(UUID transactionId, UUID organizationId,
                                      UUID walletId, long amount) {
        return new LedgerEntry(transactionId, organizationId, LedgerEntry.Direction.CREDIT,
                amount, "USD", walletId, null, null, null, null, "CAPTURE");
    }
}
