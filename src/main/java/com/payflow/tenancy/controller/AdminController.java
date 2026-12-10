package com.payflow.tenancy.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.common.web.PageCursor;
import com.payflow.ledger.LedgerEntry;
import com.payflow.ledger.LedgerEntryRepository;
import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.payment.PaymentIntent;
import com.payflow.payment.PaymentIntentService;
import com.payflow.payment.SplitRule;
import com.payflow.payment.SplitRuleService;
import com.payflow.payment.StateHistory;
import com.payflow.security.UserAuthentication;
import com.payflow.tenancy.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Cross-organization admin reads and rule-set writes (PRD 3.2): only
 * PLATFORM_ADMIN; read-only across organizations with an optional filter,
 * every call audited to the admin.access log (LLD A.4). PLATFORM_ADMIN can
 * never capture, settle, refund or withdraw (matrix rows 2/8/9/10).
 */
@RestController
@RequestMapping("/v1/admin")
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
public class AdminController {

    private static final Logger audit = LoggerFactory.getLogger("admin.access");

    private final PaymentIntentService payments;
    private final WalletRepository wallets;
    private final LedgerEntryRepository ledgerEntries;
    private final SplitRuleService splitRules;

    public AdminController(PaymentIntentService payments, WalletRepository wallets,
                           LedgerEntryRepository ledgerEntries, SplitRuleService splitRules) {
        this.payments = payments;
        this.wallets = wallets;
        this.ledgerEntries = ledgerEntries;
        this.splitRules = splitRules;
    }

    /** Same body, validation and result as PUT /v1/split-rules, for any organization. */
    @PutMapping("/organizations/{organization_id}/split-rules")
    public Map<String, Object> replaceSplitRules(
            @PathVariable UUID organization_id,
            @RequestBody SplitRuleService.WireReplaceRequest body) {
        audit("split_rules " + organization_id);
        var updated = splitRules.replaceFromWire(CurrentUser.organizationId(),
                CurrentUser.role(), organization_id, body.currency(), body.rules());
        List<Map<String, Object>> items = updated.stream().map(AdminController::ruleView).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currency", body.currency());
        out.put("rules", items);
        return out;
    }

    @GetMapping("/payment-intents")
    public Map<String, Object> paymentIntents(
            @RequestParam(required = false) UUID organization_id,
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor) {
        audit("payment_intents");
        PaymentIntent.State parsed = state == null ? null : PaymentIntent.State.valueOf(state);
        Pageable page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        List<PaymentIntent> rows = payments.pageForAdmin(organization_id, parsed,
                c == null ? null : c.createdAt(), c == null ? null : c.id(), page);
        Map<UUID, List<StateHistory.Event>> history = payments.historyOfAll(rows);
        List<Map<String, Object>> items = rows.stream()
                .map(i -> payments.view(i, history.getOrDefault(i.getId(), List.of())))
                .toList();
        String next = null;
        if (rows.size() == Math.min(Math.max(limit, 1), 200)) {
            PaymentIntent last = rows.get(rows.size() - 1);
            next = PageCursor.encode(last.getCreatedAt(), last.getId());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }

    @GetMapping("/wallets")
    public List<Map<String, Object>> wallets(@RequestParam(required = false) UUID organization_id) {
        audit("wallets");
        return wallets.pageForAdmin(organization_id).stream()
                .<Map<String, Object>>map(w -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("id", w.getId().toString());
                    body.put("organization_id", w.getOrganizationId().toString());
                    body.put("type", w.getType().name());
                    body.put("currency", w.getCurrency());
                    body.put("cached_balance", w.getCachedBalance());
                    return body;
                })
                .toList();
    }

    @GetMapping("/wallets/{id}/ledger")
    public Map<String, Object> walletLedger(@PathVariable UUID id,
                                            @RequestParam(required = false) UUID organization_id,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) UUID payment_intent_id,
                                            @RequestParam(defaultValue = "50") int limit,
                                            @RequestParam(required = false) String cursor) {
        audit("wallet_ledger " + id);
        Wallet wallet = wallets.findById(id)
                .orElseThrow(ApiProblemException::notFound);
        int effectiveLimit = Math.min(Math.max(limit, 1), 200);
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        Pageable page = PageRequest.of(0, effectiveLimit);
        List<LedgerEntry> rows = ledgerEntries.pageByWallet(wallet.getId(),
                from == null ? null : java.time.Instant.parse(from),
                to == null ? null : java.time.Instant.parse(to),
                payment_intent_id,
                c == null ? null : c.createdAt(),
                c == null ? null : c.id(), page);
        List<Map<String, Object>> items = rows.stream()
                .<Map<String, Object>>map(e -> Map.ofEntries(
                        Map.entry("id", e.getId().toString()),
                        Map.entry("transaction_group_id", e.getTransactionId().toString()),
                        Map.entry("entry_seq", 0),
                        Map.entry("entry_type", e.getDirection().name()),
                        Map.entry("amount", e.getAmount()),
                        Map.entry("currency", e.getCurrency()),
                        Map.entry("operation", e.getOperation()),
                        Map.entry("payment_intent_id", e.getPaymentIntentId() == null
                                ? null : e.getPaymentIntentId().toString()),
                        Map.entry("reverses_transaction_group_id", e.getReversesTransactionId() == null
                                ? null : e.getReversesTransactionId().toString()),
                        Map.entry("created_at", e.getCreatedAt().toString())))
                .toList();
        String next = null;
        if (rows.size() == effectiveLimit) {
            LedgerEntry last = rows.get(rows.size() - 1);
            next = PageCursor.encode(last.getCreatedAt(), last.getId());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }

    private static Map<String, Object> ruleView(SplitRule r) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", r.getId().toString());
        body.put("destination_type", r.getDestinationType().name());
        body.put("destination_wallet_id", r.getDestinationWalletId() == null
                ? null : r.getDestinationWalletId().toString());
        body.put("rule_type", r.getRuleType().name());
        body.put("value", r.getRuleType() == SplitRule.RuleType.PERCENTAGE
                ? r.getBps() : r.getFixedAmount());
        body.put("status", r.isActive() ? "ACTIVE" : "INACTIVE");
        return body;
    }

    /** One audit line per admin read: who read what, with which filter (LLD A.4). */
    private static void audit(String action) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String adminId = auth instanceof UserAuthentication ua
                ? ua.getUserId().toString() : "unknown";
        audit.info("admin_read action={} admin={} correlation={}",
                action, adminId, MDC.get("correlationId"));
    }
}
