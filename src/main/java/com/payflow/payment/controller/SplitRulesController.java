package com.payflow.payment.controller;

import com.payflow.payment.SplitRule;
import com.payflow.payment.SplitRuleService;
import com.payflow.tenancy.CurrentUser;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Split rule set management (FR-3.3); DEVELOPER denied (PRD 3.2). */
@RestController
@RequestMapping("/v1/split-rules")
@PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','PLATFORM_ADMIN')")
public class SplitRulesController {

    private final SplitRuleService service;

    public SplitRulesController(SplitRuleService service) {
        this.service = service;
    }

    public record ReplaceRequest(@NotBlank String currency,
                                 @NotEmpty List<SplitRuleService.RuleInput> rules) {
    }

    @PutMapping
    public ResponseEntity<Map<String, Object>> replace(
            @Valid @RequestBody ReplaceRequest req,
            @RequestParam(required = false) UUID organization_id) {
        var updated = service.replace(CurrentUser.organizationId(),
                CurrentUser.role(), organization_id, req.currency(), req.rules());
        // Live bps total for the dashboard editor (FR-7.5)
        int bpsTotal = updated.stream()
                .filter(r -> r.getRuleType() == SplitRule.RuleType.PERCENTAGE)
                .mapToInt(SplitRule::getBps)
                .sum();
        return ResponseEntity.ok(Map.of(
                "rules", updated.stream().<Map<String, Object>>map(r -> Map.of(
                                "destinationType", r.getDestinationType().name(),
                                "ruleType", r.getRuleType().name(),
                                "bps", r.getBps() == null ? 0 : r.getBps(),
                                "fixedAmount", r.getFixedAmount() == null ? 0 : r.getFixedAmount(),
                                "ordinal", r.getOrdinal()))
                        .toList(),
                "bpsTotal", bpsTotal));
    }

    @GetMapping
    public Map<String, Object> get(@RequestParam String currency,
                                   @RequestParam(required = false) UUID organization_id) {
        UUID orgId = CurrentUser.role() == com.payflow.tenancy.Role.PLATFORM_ADMIN
                && organization_id != null ? organization_id : CurrentUser.organizationId();
        List<SplitRule> rules = service.activeSet(orgId, currency);
        int bpsTotal = rules.stream()
                .filter(r -> r.getRuleType() == SplitRule.RuleType.PERCENTAGE)
                .mapToInt(SplitRule::getBps)
                .sum();
        return Map.of(
                "rules", rules.stream().<Map<String, Object>>map(r -> Map.of(
                                "destinationType", r.getDestinationType().name(),
                                "ruleType", r.getRuleType().name(),
                                "bps", r.getBps() == null ? 0 : r.getBps(),
                                "fixedAmount", r.getFixedAmount() == null ? 0 : r.getFixedAmount(),
                                "ordinal", r.getOrdinal()))
                        .toList(),
                "bpsTotal", bpsTotal);
    }
}
