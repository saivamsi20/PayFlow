package com.payflow.payment.controller;

import com.payflow.common.web.PageCursor;
import com.payflow.payment.PaymentIntent;
import com.payflow.payment.PaymentIntentService;
import com.payflow.payment.StateHistory;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.Role;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * PaymentIntent API (FR-3, PRD 6). Key scopes: pk_test_ may create,
 * authorize and read; sk_test_ additionally capture, settle and refund
 * (FR-1.7). Idempotency-Key is required on every mutating endpoint
 * (FR-4.1) and enforced by IdempotencyFilter. Reads follow the PRD 3.2
 * matrix; PLATFORM_ADMIN reads across organizations via /v1/admin.
 */
@RestController
@RequestMapping("/v1/payment-intents")
public class PaymentIntentController {

    private final PaymentIntentService service;

    public PaymentIntentController(PaymentIntentService service) {
        this.service = service;
    }

    public record CreateRequest(@NotNull @Min(1) @Max(10_000_000_000L) Long amount,
                                @NotBlank String currency,
                                @Size(max = 64) String merchant_reference) {
    }

    public record AuthorizeRequest(@NotBlank String payment_method_token) {
    }

    private static UUID callerOrg() {
        return CurrentUser.organizationId();
    }

    private static String idemKey(HttpServletRequest request) {
        return request.getHeader("Idempotency-Key");
    }

    /** DEVELOPER sees no ledger panels; ledger fields only for MA/FM/PA. */
    private static boolean callerMaySeeLedger() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof com.payflow.security.UserAuthentication ua) {
            return ua.role() != Role.DEVELOPER;
        }
        return false;
    }

    private static PaymentIntent.State parseState(String state) {
        if (state == null) {
            return null;
        }
        try {
            return PaymentIntent.State.valueOf(state);
        } catch (IllegalArgumentException e) {
            throw new com.payflow.common.error.ApiProblemException(
                    com.payflow.common.error.ErrorCode.VALIDATION_FAILED,
                    "state must be one of the six intent states");
        }
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER')"
            + " or hasAuthority('SCOPE_PAYMENT_CREATE')")
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateRequest req,
                                                      HttpServletRequest http) {
        PaymentIntent intent = service.create(callerOrg(), req.amount(), req.currency(),
                req.merchant_reference(), idemKey(http));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.view(intent, List.of()));
    }

    @PostMapping("/{id}/authorize")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER')"
            + " or hasAuthority('SCOPE_PAYMENT_CREATE')")
    public Map<String, Object> authorize(@PathVariable UUID id,
                                         @Valid @RequestBody AuthorizeRequest req,
                                         HttpServletRequest http) {
        PaymentIntent intent = service.authorize(callerOrg(), id, req.payment_method_token(),
                idemKey(http));
        return service.view(intent, service.historyOf(intent.getId()));
    }

    @PostMapping("/{id}/capture")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER')"
            + " or hasAuthority('SCOPE_PAYMENT_CAPTURE')")
    public Map<String, Object> capture(@PathVariable UUID id, HttpServletRequest http) {
        PaymentIntent intent = service.capture(callerOrg(), id, idemKey(http));
        return service.view(intent, service.historyOf(intent.getId()));
    }

    @PostMapping("/{id}/settle")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER')"
            + " or hasAuthority('SCOPE_PAYMENT_CAPTURE')")
    public Map<String, Object> settle(@PathVariable UUID id, HttpServletRequest http) {
        PaymentIntent intent = service.settle(callerOrg(), id, idemKey(http));
        return service.view(intent, service.historyOf(intent.getId()));
    }

    @PostMapping("/{id}/refund")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER')"
            + " or hasAuthority('SCOPE_PAYMENT_CAPTURE')")
    public Map<String, Object> refund(@PathVariable UUID id, HttpServletRequest http) {
        PaymentIntent intent = service.refund(callerOrg(), id, idemKey(http));
        return service.view(intent, service.historyOf(intent.getId()));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER','PLATFORM_ADMIN')"
            + " or hasAuthority('SCOPE_PAYMENT_READ')")
    public Map<String, Object> detail(@PathVariable UUID id) {
        return service.detail(callerOrg(), id, callerMaySeeLedger());
    }

    /** FR-3.8: cursor pagination, filter by state, newest first. */
    @GetMapping
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER','PLATFORM_ADMIN')"
            + " or hasAuthority('SCOPE_PAYMENT_READ')")
    public Map<String, Object> list(
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor) {
        PaymentIntent.State parsed = parseState(state);
        Pageable page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        List<PaymentIntent> rows = service.pageForOrg(callerOrg(), parsed,
                c == null ? null : c.createdAt(), c == null ? null : c.id(), page);
        return pageBody(rows, page.getPageSize());
    }

    private Map<String, Object> pageBody(List<PaymentIntent> rows, int effectiveLimit) {
        Map<UUID, List<StateHistory.Event>> history = service.historyOfAll(rows);
        List<Map<String, Object>> items = rows.stream()
                .map(i -> service.view(i, history.getOrDefault(i.getId(), List.of())))
                .toList();
        String next = null;
        if (rows.size() == effectiveLimit) {
            PaymentIntent last = rows.get(rows.size() - 1);
            next = PageCursor.encode(last.getCreatedAt(), last.getId());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }
}
