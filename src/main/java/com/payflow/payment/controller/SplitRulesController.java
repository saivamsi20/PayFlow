package com.payflow.payment.controller;

import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.payment.SplitRule;
import com.payflow.payment.SplitRuleService;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.OrganizationRepository;
import com.payflow.tenancy.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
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
 * Split rule set management (FR-3.3): PLATFORM_ADMIN, MERCHANT_ADMIN and
 * FINANCE_MANAGER; DEVELOPER denied (PRD 3.2 row 3). Responses follow the
 * OpenAPI SplitRuleSet schema; the PLATFORM_FEE wallet is resolved at read
 * time because its destination is decided at capture time (FR-3.3 rule 2).
 */
@RestController
@RequestMapping("/v1/split-rules")
@PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','PLATFORM_ADMIN')")
public class SplitRulesController {

    private final SplitRuleService service;
    private final WalletRepository wallets;
    private final OrganizationRepository organizations;

    public SplitRulesController(SplitRuleService service, WalletRepository wallets,
                                OrganizationRepository organizations) {
        this.service = service;
        this.wallets = wallets;
        this.organizations = organizations;
    }

    public record ReplaceRequest(@NotBlank String currency,
                                 @NotEmpty List<SplitRuleService.WireInput> rules) {
    }

    @PutMapping
    public ResponseEntity<Map<String, Object>> replace(
            @Valid @RequestBody ReplaceRequest req,
            @RequestParam(required = false) UUID organization_id) {
        var updated = service.replaceFromWire(CurrentUser.organizationId(),
                CurrentUser.role(), organization_id, req.currency(), req.rules());
        return ResponseEntity.ok(ruleSet(req.currency(), updated));
    }

    @GetMapping
    public Map<String, Object> get(@RequestParam String currency,
                                   @RequestParam(required = false) UUID organization_id) {
        UUID orgId = CurrentUser.role() == Role.PLATFORM_ADMIN
                && organization_id != null ? organization_id : CurrentUser.organizationId();
        return ruleSet(currency, service.activeSet(orgId, currency));
    }

    private Map<String, Object> ruleSet(String currency, List<SplitRule> rules) {
        UUID feeWalletId = platformFeeWalletId(currency);
        List<Map<String, Object>> items = rules.stream()
                .<Map<String, Object>>map(r -> {
                    UUID destination = r.getDestinationWalletId() != null
                            ? r.getDestinationWalletId()
                            : (r.getDestinationType() == SplitRule.DestinationType.PLATFORM_FEE
                            ? feeWalletId : null);
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("id", r.getId().toString());
                    body.put("destination_type", r.getDestinationType().name());
                    body.put("destination_wallet_id", destination == null
                            ? null : destination.toString());
                    body.put("rule_type", r.getRuleType().name());
                    body.put("value", r.getRuleType() == SplitRule.RuleType.PERCENTAGE
                            ? r.getBps() : r.getFixedAmount());
                    body.put("status", r.isActive() ? "ACTIVE" : "INACTIVE");
                    return body;
                })
                .toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("currency", currency);
        body.put("rules", items);
        return body;
    }

    private UUID platformFeeWalletId(String currency) {
        return organizations.findPlatformOrganizationId()
                .flatMap(orgId -> wallets.findByOrganizationIdAndTypeAndCurrency(
                        orgId, Wallet.WalletType.PLATFORM_FEE, currency))
                .map(Wallet::getId)
                .orElse(null);
    }
}
