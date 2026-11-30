package com.payflow.ledger;

import com.payflow.common.error.ApiProblemException;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Wallet and ledger viewing (FR-2.6) and withdrawals (FR-2.7). */
@RestController
@RequestMapping("/v1/wallets")
public class WalletController {

    private final WalletRepository wallets;
    private final LedgerEntryRepository entries;
    private final WithdrawalService withdrawals;

    public WalletController(WalletRepository wallets, LedgerEntryRepository entries,
                            WithdrawalService withdrawals) {
        this.wallets = wallets;
        this.entries = entries;
        this.withdrawals = withdrawals;
    }

    public record WithdrawalRequest(
            @NotNull @Min(1) @Max(10_000_000_000L) Long amount,
            @NotBlank String currency) {
    }

    /** Caller's org; PLATFORM_ADMIN may read another org with ?organization_id=. */
    private UUID scope(UUID requested) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof com.payflow.security.UserAuthentication ua
                && ua.role() == Role.PLATFORM_ADMIN && requested != null) {
            return requested;
        }
        return CurrentUser.organizationId();
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','PLATFORM_ADMIN')")
    public List<Map<String, Object>> list(
            @RequestParam(required = false) UUID organization_id) {
        return wallets.findByOrganizationId(scope(organization_id)).stream()
                .<Map<String, Object>>map(w -> Map.of(
                        "id", w.getId().toString(),
                        "type", w.getType().name(),
                        "currency", w.getCurrency(),
                        "cachedBalance", w.getCachedBalance()))
                .toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','PLATFORM_ADMIN')")
    public Map<String, Object> detail(@PathVariable UUID id,
                                      @RequestParam(required = false) UUID organization_id) {
        Wallet w = wallets.findByIdAndOrganizationId(id, scope(organization_id))
                .orElseThrow(ApiProblemException::notFound);
        return Map.of(
                "id", w.getId().toString(),
                "type", w.getType().name(),
                "currency", w.getCurrency(),
                "cachedBalance", w.getCachedBalance());
    }

    /** Cursor pagination, default 50, maximum 200 (FR-2.6). */
    @GetMapping("/{id}/ledger")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','PLATFORM_ADMIN')")
    public Map<String, Object> ledger(@PathVariable UUID id,
                                      @RequestParam(required = false) UUID organization_id,
                                      @RequestParam(required = false) String from,
                                      @RequestParam(required = false) String to,
                                      @RequestParam(required = false) UUID payment_intent_id,
                                      @RequestParam(defaultValue = "50") int limit,
                                      @RequestParam(required = false) String cursor) {
        Wallet wallet = wallets.findByIdAndOrganizationId(id, scope(organization_id))
                .orElseThrow(ApiProblemException::notFound);
        int effectiveLimit = Math.min(Math.max(limit, 1), 200);
        Instant fromTs = from == null ? null : Instant.parse(from);
        Instant toTs = to == null ? null : Instant.parse(to);
        Cursor parsed = cursor == null ? null : Cursor.decode(cursor);

        Pageable page = PageRequest.of(0, effectiveLimit);
        List<LedgerEntry> rows = entries.pageByWallet(wallet.getId(), fromTs, toTs,
                payment_intent_id,
                parsed == null ? null : parsed.createdAt(),
                parsed == null ? null : parsed.id(), page);

        List<Map<String, Object>> items = rows.stream()
                .<Map<String, Object>>map(e -> Map.ofEntries(
                        Map.entry("transactionId", e.getTransactionId().toString()),
                        Map.entry("direction", e.getDirection().name()),
                        Map.entry("amount", e.getAmount()),
                        Map.entry("currency", e.getCurrency()),
                        Map.entry("paymentIntentId", e.getPaymentIntentId() == null
                                ? "" : e.getPaymentIntentId().toString()),
                        Map.entry("reversesTransactionId", e.getReversesTransactionId() == null
                                ? "" : e.getReversesTransactionId().toString()),
                        Map.entry("createdAt", e.getCreatedAt().toString())))
                .toList();

        String next = null;
        if (rows.size() == effectiveLimit) {
            LedgerEntry last = rows.get(rows.size() - 1);
            next = Cursor.encode(last.getCreatedAt(), last.getId());
        }
        return Map.of("items", items, "nextCursor", next == null ? "" : next);
    }

    /** FR-2.7 — MA and FM only (PRD 3.2); requires Idempotency-Key. */
    @PostMapping("/{id}/withdrawals")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER')")
    public ResponseEntity<Map<String, Object>> withdraw(@PathVariable UUID id,
                                                        @Valid @RequestBody WithdrawalRequest req,
                                                        jakarta.servlet.http.HttpServletRequest http) {
        String key = http.getHeader("Idempotency-Key");
        UUID org = CurrentUser.organizationId();
        var result = withdrawals.withdraw(org, id, req.amount(), req.currency(), key);
        return ResponseEntity.ok(Map.of(
                "transactionId", result.transactionId().toString(),
                "amount", result.amount(),
                "currency", result.currency(),
                "balanceAfter", result.balanceAfter()));
    }

    record Cursor(Instant createdAt, UUID id) {
        static String encode(Instant createdAt, UUID id) {
            return Base64.getUrlEncoder().encodeToString(
                    (createdAt + "|" + id).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String value) {
            String raw = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 2);
            return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        }
    }
}
