package com.payflow.payment.controller;

import com.payflow.payment.PaymentIntent;
import com.payflow.payment.PaymentIntentService;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.Role;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * PaymentIntent API (FR-3, PRD 6). Key scopes: pk_test_ may create,
 * authorize and read; sk_test_ additionally capture, settle and refund
 * (FR-1.7). Idempotency-Key is required on every mutating endpoint
 * (FR-4.1) and enforced by IdempotencyFilter.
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
                                @Size(max = 64) String merchantReference) {
    }

    public record AuthorizeRequest(@NotBlank String paymentMethodToken) {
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

    @PostMapping
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER')"
            + " or hasAuthority('SCOPE_PAYMENT_CREATE')")
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateRequest req,
                                                      HttpServletRequest http) {
        PaymentIntent intent = service.create(callerOrg(), req.amount(), req.currency(),
                req.merchantReference(), idemKey(http));
        return ResponseEntity.status(HttpStatus.CREATED).body(brief(intent));
    }

    @PostMapping("/{id}/authorize")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER')"
            + " or hasAuthority('SCOPE_PAYMENT_CREATE')")
    public Map<String, Object> authorize(@PathVariable UUID id,
                                         @Valid @RequestBody AuthorizeRequest req,
                                         HttpServletRequest http) {
        return brief(service.authorize(callerOrg(), id, req.paymentMethodToken(), idemKey(http)));
    }

    @PostMapping("/{id}/capture")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER')"
            + " or hasAuthority('SCOPE_PAYMENT_CAPTURE')")
    public Map<String, Object> capture(@PathVariable UUID id, HttpServletRequest http) {
        return brief(service.capture(callerOrg(), id, idemKey(http)));
    }

    @PostMapping("/{id}/settle")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER')"
            + " or hasAuthority('SCOPE_PAYMENT_CAPTURE')")
    public Map<String, Object> settle(@PathVariable UUID id, HttpServletRequest http) {
        return brief(service.settle(callerOrg(), id, idemKey(http)));
    }

    @PostMapping("/{id}/refund")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER')"
            + " or hasAuthority('SCOPE_PAYMENT_CAPTURE')")
    public Map<String, Object> refund(@PathVariable UUID id, HttpServletRequest http) {
        return brief(service.refund(callerOrg(), id, idemKey(http)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER','PLATFORM_ADMIN')"
            + " or hasAuthority('SCOPE_PAYMENT_READ')")
    public Map<String, Object> detail(@PathVariable UUID id) {
        return service.detail(callerOrg(), id, callerMaySeeLedger());
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER','PLATFORM_ADMIN')"
            + " or hasAuthority('SCOPE_PAYMENT_READ')")
    public List<Map<String, Object>> list(
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "50") int limit) {
        PaymentIntent.State parsed = state == null ? null : PaymentIntent.State.valueOf(state);
        return service.list(callerOrg(), parsed, limit).stream()
                .<Map<String, Object>>map(this::brief)
                .toList();
    }

    private Map<String, Object> brief(PaymentIntent intent) {
        return Map.of(
                "id", intent.getId().toString(),
                "amount", intent.getAmount(),
                "currency", intent.getCurrency(),
                "state", intent.getState().name(),
                "merchantReference", intent.getMerchantReference() == null
                        ? "" : intent.getMerchantReference(),
                "createdAt", intent.getCreatedAt().toString());
    }
}
