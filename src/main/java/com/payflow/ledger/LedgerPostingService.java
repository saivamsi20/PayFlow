package com.payflow.ledger;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The single posting path (FR-2.2): the only component that inserts
 * ledger_entries or changes cached_balance. Runs inside the caller's
 * transaction (mandatory); validation failures throw and roll back.
 */
@Service
public class LedgerPostingService {

    public static final String EXTERNAL_PAYER = "EXTERNAL_PAYER";
    public static final String EXTERNAL_PAYOUT = "EXTERNAL_PAYOUT";

    private final LedgerEntryRepository entries;
    private final WalletRepository wallets;
    private final io.micrometer.core.instrument.MeterRegistry meters;

    public LedgerPostingService(LedgerEntryRepository entries, WalletRepository wallets,
                                io.micrometer.core.instrument.MeterRegistry meters) {
        this.entries = entries;
        this.wallets = wallets;
        this.meters = meters;
    }

    /**
     * A leg: either a wallet leg (walletId set) or an external leg
     * (externalRef set, walletId null).
     */
    public record Leg(UUID walletId, String externalRef, LedgerEntry.Direction direction,
                      long amount) {
        public static Leg of(UUID walletId, LedgerEntry.Direction direction, long amount) {
            return new Leg(walletId, null, direction, amount);
        }

        public static Leg external(String externalRef, LedgerEntry.Direction direction, long amount) {
            return new Leg(null, externalRef, direction, amount);
        }
    }

    public record PostingRequest(UUID transactionId, UUID organizationId, String currency,
                                 UUID paymentIntentId, UUID reversesTransactionId,
                                 String idempotencyKey, String operation, List<Leg> legs) {
    }

    /** Posts the transaction; throws IllegalStateException on invariant violation. */
    @Transactional(propagation = Propagation.MANDATORY)   // FR-2.2/FR-3.9: always inside the caller's unit
    public void post(PostingRequest request) {
        List<Leg> legs = request.legs();
        if (legs == null || legs.size() < 2) {
            throw new IllegalStateException("A posting needs at least 2 entries");
        }
        for (Leg leg : legs) {
            if (leg.amount() <= 0) {
                throw new IllegalStateException("Every entry amount must be > 0");
            }
            if ((leg.walletId() == null) == (leg.externalRef() == null)) {
                throw new IllegalStateException("A leg is either a wallet leg or an external leg");
            }
            if (leg.externalRef() != null && !leg.externalRef().equals(EXTERNAL_PAYER)
                    && !leg.externalRef().equals(EXTERNAL_PAYOUT)) {
                throw new IllegalStateException("Unknown external_ref: " + leg.externalRef());
            }
        }

        String currency = request.currency();
        if (!isValidCurrency(currency)) {
            throw new IllegalStateException("Unsupported currency: " + currency);
        }

        long signed = 0;
        Map<UUID, Long> deltas = new HashMap<>();

        for (Leg leg : legs) {
            signed += leg.direction() == LedgerEntry.Direction.CREDIT ? leg.amount() : -leg.amount();
            if (leg.walletId() != null) {
                Wallet wallet = wallets.findById(leg.walletId())
                        .orElseThrow(() -> new IllegalStateException("Unknown wallet " + leg.walletId()));
                if (!wallet.getCurrency().equals(currency)) {
                    throw new IllegalStateException("Wallet currency mismatch for " + wallet.getId());
                }
                deltas.merge(wallet.getId(),
                        leg.direction() == LedgerEntry.Direction.CREDIT ? leg.amount() : -leg.amount(),
                        Long::sum);
            }
        }
        if (signed != 0) {
            throw new IllegalStateException("SUM(CREDIT) - SUM(DEBIT) must be 0");
        }
        meters.counter("payflow_ledger_postings_total").increment();   // PRD 7.5

        UUID organizationId = request.organizationId();
        for (Leg leg : legs) {
            UUID legOrg = leg.walletId() != null
                    ? wallets.findById(leg.walletId()).orElseThrow().getOrganizationId()
                    : organizationId;
            entries.save(new LedgerEntry(request.transactionId(), legOrg, leg.direction(),
                    leg.amount(), currency, leg.walletId(), leg.externalRef(),
                    request.paymentIntentId(), request.reversesTransactionId(),
                    request.idempotencyKey(), request.operation()));
        }

        // cached_balance changes in the same transaction as the entries (FR-2.5);
        // iterate merged deltas so a wallet touched by two legs updates exactly once.
        for (Map.Entry<UUID, Long> delta : deltas.entrySet()) {
            Wallet wallet = wallets.findById(delta.getKey())
                    .orElseThrow(() -> new IllegalStateException("Unknown wallet " + delta.getKey()));
            wallet.credit(delta.getValue());
            wallets.save(wallet);
        }
    }

    public static boolean isValidCurrency(String code) {
        try {
            Currency c = Currency.getInstance(code);
            return "INR".equals(c.getCurrencyCode()) || "USD".equals(c.getCurrencyCode());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
