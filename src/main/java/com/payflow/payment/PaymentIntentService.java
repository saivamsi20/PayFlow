package com.payflow.payment;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.idempotency.OptimisticRetryExecutor;
import com.payflow.idempotency.WalletLockManager;
import com.payflow.ledger.LedgerEntry;
import com.payflow.ledger.LedgerEntryRepository;
import com.payflow.ledger.LedgerPostingService;
import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.outbox.OutboxEventRepository;
import com.payflow.outbox.OutboxService;
import com.payflow.tenancy.OrganizationRepository;
import org.slf4j.MDC;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * PaymentIntent transitions (FR-3.1 - FR-3.9). Every transition is one
 * transactional unit containing the state change, the ledger posting, the
 * cached_balance updates and the OutboxEvent insert (FR-3.9), guarded by
 * wallet locks acquired before the transaction opens (FR-4.6) and
 * optimistic-lock retries (FR-4.7).
 */
@Service
public class PaymentIntentService {

    private final PaymentIntentRepository intents;
    private final SplitRuleRepository splitRules;
    private final WalletRepository wallets;
    private final LedgerEntryRepository ledgerEntries;
    private final LedgerPostingService posting;
    private final OutboxService outbox;
    private final WalletLockManager lockManager;
    private final OptimisticRetryExecutor retry;
    private final TransactionTemplate tx;
    private final com.payflow.outbox.OutboxEventRepository outboxEvents;
    private final OrganizationRepository organizations;

    public PaymentIntentService(PaymentIntentRepository intents,
                                SplitRuleRepository splitRules,
                                WalletRepository wallets,
                                LedgerEntryRepository ledgerEntries,
                                LedgerPostingService posting,
                                OutboxService outbox,
                                OutboxEventRepository outboxEvents,
                                WalletLockManager lockManager,
                                OptimisticRetryExecutor retry,
                                OrganizationRepository organizations,
                                PlatformTransactionManager transactionManager) {
        this.intents = intents;
        this.splitRules = splitRules;
        this.wallets = wallets;
        this.ledgerEntries = ledgerEntries;
        this.posting = posting;
        this.outbox = outbox;
        this.lockManager = lockManager;
        this.retry = retry;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setTimeout(5);   // FR-4.8
        this.outboxEvents = outboxEvents;
        this.organizations = organizations;
    }

    // ---------------------------------------------------------------- create

    public PaymentIntent create(UUID organizationId, long amount, String currency,
                                String merchantReference, String idempotencyKey) {
        validateAmount(amount);
        requireCurrency(currency);
        List<SplitRule> activeRules = splitRules
                .findByOrganizationIdAndCurrencyAndActiveTrueOrderByOrdinalAsc(organizationId,
                        currency);
        if (activeRules.isEmpty()) {
            throw new ApiProblemException(ErrorCode.SPLIT_RULES_INVALID,
                    "No active split rule set for this currency");
        }
        SplitSnapshot snapshot = SplitSnapshot.of(activeRules);
        long fixedTotal = snapshot.legs().stream()
                .filter(l -> "FIXED".equals(l.ruleType()))
                .mapToLong(SplitSnapshot.Leg::fixedAmount)
                .sum();
        if (fixedTotal >= amount) {
            throw new ApiProblemException(ErrorCode.SPLIT_FIXED_EXCEEDS_AMOUNT,
                    "FIXED rules total is not strictly below the amount");
        }
        return retry.execute(() -> tx.execute(status -> {
            PaymentIntent intent = new PaymentIntent(organizationId, amount, currency,
                    merchantReference, snapshot.toJson(), idempotencyKey);
            intents.save(intent);
            MDC.put("paymentIntentId", intent.getId().toString());
            outbox.append(OutboxService.PAYMENT_INTENT_CREATED, intent.getId(),
                    organizationId,
                    com.payflow.common.json.Json.write(Map.of(
                            "paymentIntentId", intent.getId().toString(),
                            "amount", amount, "currency", currency)));
            return intent;
        }));
    }

    // -------------------------------------------------------------- authorize

    public PaymentIntent authorize(UUID organizationId, UUID intentId,
                                   String paymentMethodToken, String idempotencyKey) {
        AuthorizeOutcome outcome = retry.execute(() -> tx.execute(status -> {
            PaymentIntent intent = load(organizationId, intentId);
            MDC.put("paymentIntentId", intent.getId().toString());
            if (intent.getState() != PaymentIntent.State.CREATED) {
                throw invalidState(intent);
            }
            switch (paymentMethodToken == null ? "" : paymentMethodToken) {
                case "pm_test_approve" -> {
                    intent.transitionTo(PaymentIntent.State.AUTHORIZED);
                    intents.save(intent);
                    outbox.append(OutboxService.PAYMENT_INTENT_AUTHORIZED, intent.getId(),
                            organizationId, com.payflow.common.json.Json.write(Map.of(
                                    "paymentIntentId", intent.getId().toString())));
                    return new AuthorizeOutcome(intent, false);
                }
                case "pm_test_decline" -> {
                    // FR-3.2: CREATED -> FAILED plus payment_intent.failed are
                    // committed first. The 402 is raised after this transaction
                    // returns, so the rollback never undoes the FAILED state or
                    // the event (LLD transition table, row "fail").
                    intent.transitionTo(PaymentIntent.State.FAILED);
                    intents.save(intent);
                    outbox.append(OutboxService.PAYMENT_INTENT_FAILED, intent.getId(),
                            organizationId, com.payflow.common.json.Json.write(Map.of(
                                    "paymentIntentId", intent.getId().toString())));
                    return new AuthorizeOutcome(intent, true);
                }
                default -> throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                        "payment_method_token must be pm_test_approve or pm_test_decline");
            }
        }));
        if (outcome.declined()) {
            throw new ApiProblemException(ErrorCode.PAYMENT_DECLINED,
                    "The built-in test authorizer declined this payment",
                    Map.of("payment_intent_id", outcome.intent().getId().toString()));
        }
        return outcome.intent();
    }

    /** What the authorize transaction committed; a decline is answered after commit. */
    private record AuthorizeOutcome(PaymentIntent intent, boolean declined) {
    }

    // ---------------------------------------------------------------- capture

    public PaymentIntent capture(UUID organizationId, UUID intentId, String idempotencyKey) {
        PaymentIntent intent = load(organizationId, intentId);
        MDC.put("paymentIntentId", intent.getId().toString());
        if (intent.getState() != PaymentIntent.State.AUTHORIZED) {
            throw invalidState(intent);
        }
        SplitSnapshot snapshot = SplitSnapshot.fromJson(intent.getSplitSnapshot());
        // FR-3.3 rule 2: the PLATFORM_FEE leg names no wallet in the snapshot; it
        // is routed to the platform fee wallet here, before any wallet is locked.
        SplitSnapshot.ComputedSplit split = snapshot.compute(intent.getAmount())
                .resolvePlatformFee(platformFeeWallet(intent.getCurrency()).getId());

        List<UUID> touchedWallets = split.walletIds();

        try (WalletLockManager.LockedWallets ignored = lockManager.lockAll(touchedWallets)) {
            return retry.execute(() -> tx.execute(status -> {
                PaymentIntent current = load(organizationId, intentId);
                if (current.getState() != PaymentIntent.State.AUTHORIZED) {
                    throw invalidState(current);
                }
                UUID transactionId = UUID.randomUUID();
                List<LedgerPostingService.Leg> legs = new ArrayList<>();
                legs.add(LedgerPostingService.Leg.external(
                        LedgerPostingService.EXTERNAL_PAYER,
                        LedgerEntry.Direction.DEBIT, current.getAmount()));
                for (SplitSnapshot.ComputedLeg leg : split.legs()) {
                    legs.add(LedgerPostingService.Leg.of(leg.walletId(),
                            LedgerEntry.Direction.CREDIT, leg.amount()));
                }
                long escrowAmount = split.legs().stream()
                        .filter(l -> "ESCROW".equals(l.source().destinationType()))
                        .mapToLong(SplitSnapshot.ComputedLeg::amount)
                        .sum();
                posting.post(new LedgerPostingService.PostingRequest(
                        transactionId, organizationId, current.getCurrency(),
                        current.getId(), null, idempotencyKey, "CAPTURE", legs));
                current.markCaptured(transactionId, escrowAmount);
                intents.save(current);
                outbox.append(OutboxService.PAYMENT_INTENT_CAPTURED, current.getId(),
                        organizationId, com.payflow.common.json.Json.write(Map.of(
                                "paymentIntentId", current.getId().toString(),
                                "amount", current.getAmount(),
                                "escrowAmount", escrowAmount)));
                return current;
            }));
        }
    }

    // ---------------------------------------------------------------- settle

    public PaymentIntent settle(UUID organizationId, UUID intentId, String idempotencyKey) {
        PaymentIntent intent = load(organizationId, intentId);
        MDC.put("paymentIntentId", intent.getId().toString());
        if (intent.getState() != PaymentIntent.State.CAPTURED) {
            throw invalidState(intent);
        }
        Wallet escrow = walletFor(organizationId, Wallet.WalletType.ESCROW, intent.getCurrency());
        Wallet available = walletFor(organizationId, Wallet.WalletType.AVAILABLE,
                intent.getCurrency());
        // Read the escrow leg of the capture transaction back for audit safety.
        long escrowAmount = ledgerEntries.findByTransactionId(intent.getCaptureTransactionId())
                .stream()
                .filter(e -> e.getDirection() == LedgerEntry.Direction.CREDIT)
                .filter(e -> intent.getId().equals(e.getPaymentIntentId()))
                .filter(e -> escrow.getId().equals(e.getWalletId()))
                .mapToLong(LedgerEntry::getAmount)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Capture escrow leg not found"));

        try (WalletLockManager.LockedWallets ignored =
                     lockManager.lockAll(List.of(escrow.getId(), available.getId()))) {
            return retry.execute(() -> tx.execute(status -> {
                PaymentIntent current = load(organizationId, intentId);
                if (current.getState() != PaymentIntent.State.CAPTURED) {
                    throw invalidState(current);
                }
                UUID transactionId = UUID.randomUUID();
                posting.post(new LedgerPostingService.PostingRequest(
                        transactionId, organizationId, current.getCurrency(),
                        current.getId(), null, idempotencyKey, "SETTLE",
                        List.of(
                                LedgerPostingService.Leg.of(escrow.getId(),
                                        LedgerEntry.Direction.DEBIT, escrowAmount),
                                LedgerPostingService.Leg.of(available.getId(),
                                        LedgerEntry.Direction.CREDIT, escrowAmount))));
                current.transitionTo(PaymentIntent.State.SETTLED);
                intents.save(current);
                outbox.append(OutboxService.PAYMENT_INTENT_SETTLED, current.getId(),
                        organizationId, com.payflow.common.json.Json.write(Map.of(
                                "paymentIntentId", current.getId().toString(),
                                "escrowAmount", escrowAmount)));
                return current;
            }));
        }
    }

    // ---------------------------------------------------------------- refund

    public PaymentIntent refund(UUID organizationId, UUID intentId, String idempotencyKey) {
        PaymentIntent intent = load(organizationId, intentId);
        MDC.put("paymentIntentId", intent.getId().toString());
        if (intent.getState() != PaymentIntent.State.CAPTURED
                && intent.getState() != PaymentIntent.State.SETTLED) {
            throw invalidState(intent);
        }
        List<LedgerEntry> captureLegs = ledgerEntries
                .findByTransactionId(intent.getCaptureTransactionId());

        Wallet escrow = walletFor(organizationId, Wallet.WalletType.ESCROW, intent.getCurrency());
        Wallet available = walletFor(organizationId, Wallet.WalletType.AVAILABLE,
                intent.getCurrency());

        // One DEBIT per original credit leg, taken from the wallet that holds
        // the money now (FR-3.7); merchant share leaves ESCROW if CAPTURED
        // and AVAILABLE if SETTLED.
        Map<UUID, Long> debits = new LinkedHashMap<>();
        for (LedgerEntry leg : captureLegs) {
            if (leg.getDirection() != LedgerEntry.Direction.CREDIT || leg.getWalletId() == null) {
                continue;
            }
            UUID source;
            if (escrow.getId().equals(leg.getWalletId())) {
                source = intent.getState() == PaymentIntent.State.CAPTURED
                        ? escrow.getId() : available.getId();
            } else {
                source = leg.getWalletId();
            }
            debits.merge(source, leg.getAmount(), Long::sum);
        }

        // Pre-flight: every reversal wallet must cover its share (FR-3.7/E11)
        List<String> shortWallets = new ArrayList<>();
        for (Map.Entry<UUID, Long> e : debits.entrySet()) {
            Wallet w = wallets.findById(e.getKey())
                    .orElseThrow(() -> new IllegalStateException("Reversal wallet missing"));
            if (w.getCachedBalance() < e.getValue()) {
                shortWallets.add(w.getId().toString());
            }
        }
        if (!shortWallets.isEmpty()) {
            throw new ApiProblemException(ErrorCode.INSUFFICIENT_BALANCE,
                    "Refund blocked: reversal wallet balance below the reversal amount",
                    Map.of("short_wallet_ids", shortWallets));
        }

        try (WalletLockManager.LockedWallets ignored =
                     lockManager.lockAll(new ArrayList<>(debits.keySet()))) {
            return retry.execute(() -> tx.execute(status -> {
                PaymentIntent current = load(organizationId, intentId);
                if (current.getState() != PaymentIntent.State.CAPTURED
                        && current.getState() != PaymentIntent.State.SETTLED) {
                    throw invalidState(current);
                }
                // E11 race guard: balances are re-checked inside the locks, so a
                // concurrent withdrawal cannot turn the reversal into a CHECK
                // violation (500); it answers 422 INSUFFICIENT_BALANCE.
                List<String> stillShort = new ArrayList<>();
                for (Map.Entry<UUID, Long> e : debits.entrySet()) {
                    Wallet w = wallets.findById(e.getKey())
                            .orElseThrow(() -> new IllegalStateException("Reversal wallet missing"));
                    if (w.getCachedBalance() < e.getValue()) {
                        stillShort.add(w.getId().toString());
                    }
                }
                if (!stillShort.isEmpty()) {
                    throw new ApiProblemException(ErrorCode.INSUFFICIENT_BALANCE,
                            "Refund blocked: reversal wallet balance below the reversal amount",
                            Map.of("short_wallet_ids", stillShort));
                }
                UUID transactionId = UUID.randomUUID();
                List<LedgerPostingService.Leg> legs = new ArrayList<>();
                for (Map.Entry<UUID, Long> e : debits.entrySet()) {
                    legs.add(LedgerPostingService.Leg.of(e.getKey(),
                            LedgerEntry.Direction.DEBIT, e.getValue()));
                }
                legs.add(LedgerPostingService.Leg.external(LedgerPostingService.EXTERNAL_PAYER,
                        LedgerEntry.Direction.CREDIT, current.getAmount()));
                posting.post(new LedgerPostingService.PostingRequest(
                        transactionId, organizationId, current.getCurrency(),
                        current.getId(), current.getCaptureTransactionId(), idempotencyKey,
                        "REFUND", legs));
                current.transitionTo(PaymentIntent.State.REFUNDED);
                intents.save(current);
                outbox.append(OutboxService.PAYMENT_INTENT_REFUNDED, current.getId(),
                        organizationId, com.payflow.common.json.Json.write(Map.of(
                                "paymentIntentId", current.getId().toString(),
                                "reversesTransactionId",
                                current.getCaptureTransactionId().toString())));
                return current;
            }));
        }
    }

    // ------------------------------------------------------------------ read

    public Map<String, Object> detail(UUID organizationId, UUID intentId,
                                      boolean includeLedger) {
        PaymentIntent intent = load(organizationId, intentId);
        Map<String, Object> body = new HashMap<>(view(intent, historyOf(intent.getId())));
        if (includeLedger) {
            List<Map<String, Object>> entries = ledgerEntries
                    .findByPaymentIntentIdOrderByCreatedAtAscIdAsc(intent.getId()).stream()
                    .<Map<String, Object>>map(e -> Map.of(
                            "transaction_group_id", e.getTransactionId().toString(),
                            "entry_type", e.getDirection().name(),
                            "amount", e.getAmount(),
                            "walletId", e.getWalletId() == null ? "" : e.getWalletId().toString(),
                            "externalRef", e.getExternalRef() == null ? "" : e.getExternalRef(),
                            "created_at", e.getCreatedAt().toString()))
                    .toList();
            body.put("ledgerEntries", entries);
        }
        return body;
    }

    /** Outbox events of one intent, chronological (FR-3.8 state history). */
    public List<StateHistory.Event> historyOf(UUID intentId) {
        return outboxEvents.findByAggregateIdOrderByCreatedAtAsc(intentId).stream()
                .map(e -> new StateHistory.Event(e.getEventType(), e.getCreatedAt()))
                .toList();
    }

    /** Outbox events for a page of intents in one query, grouped by intent. */
    public Map<UUID, List<StateHistory.Event>> historyOfAll(List<PaymentIntent> intents) {
        Map<UUID, List<StateHistory.Event>> byIntent = new HashMap<>();
        if (intents.isEmpty()) {
            return byIntent;
        }
        outboxEvents.findByAggregateIdInOrderByCreatedAtAscIdAsc(
                        intents.stream().map(PaymentIntent::getId).toList())
                .forEach(e -> byIntent.computeIfAbsent(e.getAggregateId(), k -> new ArrayList<>())
                        .add(new StateHistory.Event(e.getEventType(), e.getCreatedAt())));
        return byIntent;
    }

    /** OpenAPI PaymentIntent object (FR-3.8): snake_case members, legs and history. */
    public Map<String, Object> view(PaymentIntent intent, List<StateHistory.Event> events) {
        SplitSnapshot snapshot = SplitSnapshot.fromJson(intent.getSplitSnapshot());
        UUID platformFeeWalletId = null;
        try {
            platformFeeWalletId = platformFeeWallet(intent.getCurrency()).getId();
        } catch (IllegalStateException unresolved) {
            // no platform wallet seeded: legs keep the snapshot value (null)
        }
        UUID feeWalletId = platformFeeWalletId;
        Map<String, Object> body = new HashMap<>();
        body.put("id", intent.getId().toString());
        body.put("organization_id", intent.getOrganizationId().toString());
        body.put("amount", intent.getAmount());
        body.put("currency", intent.getCurrency());
        body.put("state", intent.getState().name());
        body.put("merchant_reference", intent.getMerchantReference());
        body.put("split_snapshot", snapshot.legs().stream()
                .<Map<String, Object>>map(leg -> {
                    String walletId = leg.destinationWalletId() != null
                            ? leg.destinationWalletId().toString()
                            : ("PLATFORM_FEE".equals(leg.destinationType()) && feeWalletId != null
                            ? feeWalletId.toString() : null);
                    Map<String, Object> legBody = new HashMap<>();
                    legBody.put("rule_id", leg.ruleId() == null ? null : leg.ruleId().toString());
                    legBody.put("destination_wallet_id", walletId);
                    legBody.put("destination_type", leg.destinationType());
                    legBody.put("rule_type", leg.ruleType());
                    legBody.put("value", "FIXED".equals(leg.ruleType())
                            ? leg.fixedAmount() : leg.bps());
                    return legBody;
                })
                .toList());
        body.put("state_history", StateHistory.of(events));
        body.put("created_at", intent.getCreatedAt().toString());
        body.put("updated_at", intent.getUpdatedAt().toString());
        return body;
    }

    public List<PaymentIntent> list(UUID organizationId, PaymentIntent.State state, int limit) {
        Pageable page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        return intents.pageByOrg(organizationId, state == null ? null : state.name(), page);
    }

    /** FR-3.8: keyset page for the caller's organization. */
    public List<PaymentIntent> pageForOrg(UUID organizationId, PaymentIntent.State state,
                                          java.time.Instant cursorCreatedAt, UUID cursorId,
                                          Pageable page) {
        return intents.pageByOrgKeyset(organizationId, state == null ? null : state.name(),
                cursorCreatedAt, cursorId, page);
    }

    /** PRD 3.2: PLATFORM_ADMIN reads across organizations, optionally filtered. */
    public List<PaymentIntent> pageForAdmin(UUID organizationFilter, PaymentIntent.State state,
                                            java.time.Instant cursorCreatedAt, UUID cursorId,
                                            Pageable page) {
        return intents.pageForAdmin(organizationFilter, state == null ? null : state.name(),
                cursorCreatedAt, cursorId, page);
    }

    // --------------------------------------------------------------- helpers

    private PaymentIntent load(UUID organizationId, UUID intentId) {
        return intents.findByIdAndOrganizationId(intentId, organizationId)
                .orElseThrow(ApiProblemException::notFound);
    }

    private Wallet walletFor(UUID organizationId, Wallet.WalletType type, String currency) {
        return wallets.findByOrganizationIdAndTypeAndCurrency(organizationId, type, currency)
                .orElseThrow(() -> new IllegalStateException(
                        "Missing " + type + " wallet in " + currency));
    }

    /**
     * The PLATFORM_FEE rule carries no destination wallet (split_rules_dest_wallet);
     * its leg goes to the platform organization's PLATFORM_FEE wallet of the
     * intent's currency at capture time (FR-3.3 rule 2). The platform
     * organization is the one seeded with kind = PLATFORM (FR-1.2); anything
     * else is a misconfiguration and fails before any lock is taken.
     */
    private Wallet platformFeeWallet(String currency) {
        UUID platformOrgId = organizations.findPlatformOrganizationId()
                .orElseThrow(() -> new IllegalStateException(
                        "No PLATFORM organization; the bootstrap did not run"));
        return wallets.findByOrganizationIdAndTypeAndCurrency(platformOrgId,
                        Wallet.WalletType.PLATFORM_FEE, currency)
                .orElseThrow(() -> new IllegalStateException(
                        "No PLATFORM_FEE wallet for the platform organization in " + currency));
    }

    private static ApiProblemException invalidState(PaymentIntent intent) {
        return new ApiProblemException(ErrorCode.INVALID_STATE_TRANSITION,
                "Action not allowed from state " + intent.getState());
    }

    private static void validateAmount(long amount) {
        if (amount < 1 || amount > 10_000_000_000L) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "amount must be between 1 and 10,000,000,000 minor units");
        }
    }

    private static void requireCurrency(String currency) {
        if (!"INR".equals(currency) && !"USD".equals(currency)) {
            throw new ApiProblemException(ErrorCode.CURRENCY_MISMATCH,
                    "currency must be INR or USD");
        }
    }
}
