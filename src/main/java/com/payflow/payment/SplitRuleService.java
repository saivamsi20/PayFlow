package com.payflow.payment;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.tenancy.OrganizationRepository;
import com.payflow.tenancy.Role;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Split rule set replacement (FR-3.3): validates the six rules, then
 * deactivates the current set and inserts the new rows in one transaction.
 * On any failure the previously active set stays active (E5).
 */
@Service
public class SplitRuleService {

    private final SplitRuleRepository splitRules;
    private final WalletRepository wallets;
    private final OrganizationRepository organizations;
    /** FR-3.3 rule 2: the minimum PLATFORM_FEE share, configurable (payflow.platform-min-fee-bps). */
    private final int minFeeBps;

    public SplitRuleService(SplitRuleRepository splitRules, WalletRepository wallets,
                            OrganizationRepository organizations,
                            @org.springframework.beans.factory.annotation.Value(
                                    "${payflow.platform-min-fee-bps:100}") int minFeeBps) {
        this.splitRules = splitRules;
        this.wallets = wallets;
        this.organizations = organizations;
        this.minFeeBps = minFeeBps;
    }

    public record RuleInput(String destinationType, UUID destinationWalletId,
                            UUID subVendorOrganizationId, String ruleType, Integer bps,
                            Long fixedAmount, int ordinal) {
    }

    /** Contract input (openapi SplitRuleItem): value is bps or fixed amount, no ordinal. */
    public record WireInput(String destination_type, UUID sub_vendor_organization_id,
                            String rule_type, Long value) {
    }

    public record WireReplaceRequest(String currency, List<WireInput> rules) {
    }

    /** Maps the OpenAPI SplitRuleItem list to the internal rule inputs (ordinal = position). */
    public List<SplitRule> replaceFromWire(UUID callerOrganizationId, Role callerRole,
                                           UUID targetOrganizationId, String currency,
                                           List<WireInput> inputs) {
        List<RuleInput> mapped = new java.util.ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            WireInput wire = inputs.get(i);
            boolean percentage = "PERCENTAGE".equals(wire.rule_type());
            mapped.add(new RuleInput(wire.destination_type(), null,
                    wire.sub_vendor_organization_id(), wire.rule_type(),
                    percentage ? (wire.value() == null ? null : wire.value().intValue()) : null,
                    percentage ? null : wire.value(), i + 1));
        }
        return replace(callerOrganizationId, callerRole, targetOrganizationId, currency, mapped);
    }

    @Transactional
    public List<SplitRule> replace(UUID callerOrganizationId, Role callerRole,
                                   UUID targetOrganizationId, String currency,
                                   List<RuleInput> inputs) {
        // PLATFORM_ADMIN may write split rule sets for any Organization (PRD 3.2)
        UUID orgId = callerRole == Role.PLATFORM_ADMIN && targetOrganizationId != null
                ? targetOrganizationId
                : callerOrganizationId;
        if (!"INR".equals(currency) && !"USD".equals(currency)) {
            throw new ApiProblemException(ErrorCode.CURRENCY_MISMATCH,
                    "Rule set currency must be INR or USD");
        }
        if (inputs == null || inputs.isEmpty()) {
            throw invalid("the rule set is empty", 0);
        }

        int escrowCount = 0;
        int feeCount = 0;
        int percentageTotal = 0;
        var vendorWallets = new java.util.HashSet<UUID>();

        for (int i = 0; i < inputs.size(); i++) {
            int ruleNumber = i + 1;
            RuleInput in = inputs.get(i);
            SplitRule.DestinationType dest = parse(in.destinationType(), ruleNumber);
            SplitRule.RuleType type = parseType(in.ruleType(), ruleNumber);

            switch (dest) {
                case PLATFORM_FEE -> {
                    if (type != SplitRule.RuleType.PERCENTAGE) {
                        throw invalid("PLATFORM_FEE must be PERCENTAGE", ruleNumber);
                    }
                    if (in.bps() == null || in.bps() < minFeeBps) {
                        throw invalid("PLATFORM_FEE must be at least " + minFeeBps + " bps", ruleNumber);
                    }
                    if (in.destinationWalletId() != null || in.subVendorOrganizationId() != null) {
                        throw invalid("PLATFORM_FEE resolves to the platform wallet", ruleNumber);
                    }
                    feeCount++;
                    percentageTotal += in.bps();
                }
                case ESCROW -> {
                    if (type != SplitRule.RuleType.PERCENTAGE) {
                        throw invalid("ESCROW must be PERCENTAGE", ruleNumber);
                    }
                    // Exactly one ESCROW rule targeting the caller's own ESCROW wallet
                    UUID expected = escrowWallet(orgId, currency, ruleNumber);
                    if (!expected.equals(in.destinationWalletId())) {
                        throw invalid("ESCROW must target the caller's own ESCROW wallet",
                                ruleNumber);
                    }
                    if (in.subVendorOrganizationId() != null) {
                        throw invalid("ESCROW has no sub-vendor", ruleNumber);
                    }
                    escrowCount++;
                    percentageTotal += in.bps() == null ? 0 : in.bps();
                }
                case AVAILABLE -> {
                    if (in.subVendorOrganizationId() == null) {
                        throw invalid("AVAILABLE rules need a sub-vendor organization",
                                ruleNumber);
                    }
                    var vendor = organizations.findById(in.subVendorOrganizationId())
                            .orElseThrow(() -> invalid("sub-vendor organization not found",
                                    ruleNumber));
                    if (!callerRole.equals(Role.PLATFORM_ADMIN)
                            && !orgId.equals(vendor.getParentOrganizationId())) {
                        throw invalid("sub-vendor does not belong to the caller's organization",
                                ruleNumber);
                    }
                    UUID walletId = availableWallet(in.subVendorOrganizationId(), currency,
                            ruleNumber);
                    if (in.destinationWalletId() != null
                            && !walletId.equals(in.destinationWalletId())) {
                        throw invalid("destination wallet must be the vendor AVAILABLE wallet",
                                ruleNumber);
                    }
                    if (!vendorWallets.add(in.subVendorOrganizationId())) {
                        throw invalid("each sub-vendor may appear at most once", ruleNumber);
                    }
                    if (type == SplitRule.RuleType.PERCENTAGE) {
                        if (in.bps() == null || in.bps() < 1 || in.bps() > 10_000) {
                            throw invalid("PERCENTAGE bps must be 1..10000", ruleNumber);
                        }
                        percentageTotal += in.bps();
                    } else if (in.fixedAmount() == null || in.fixedAmount() < 1) {
                        throw invalid("FIXED amount must be at least 1", ruleNumber);
                    }
                }
                default -> throw invalid("unknown destination type", ruleNumber);
            }
            if (type == SplitRule.RuleType.PERCENTAGE && in.bps() == null) {
                throw invalid("PERCENTAGE rules need bps", ruleNumber);
            }
        }

        if (escrowCount != 1) {
            throw invalid("exactly one ESCROW rule is required", 0);
        }
        if (feeCount != 1) {
            throw invalid("exactly one PLATFORM_FEE rule is required", 0);
        }
        if (percentageTotal != 10_000) {
            throw invalid("PERCENTAGE rules must sum to exactly 10000 bps", 0);
        }
        if (inputs.size() - escrowCount - feeCount > 10) {
            throw invalid("at most 10 AVAILABLE rules are allowed", 0);
        }

        // Valid: replace the whole set atomically (FR-3.3)
        List<SplitRule> current = splitRules
                .findByOrganizationIdAndCurrencyOrderByOrdinalAsc(orgId, currency);
        current.forEach(SplitRule::deactivate);
        splitRules.saveAll(current);

        List<SplitRule> fresh = inputs.stream()
                .map(in -> new SplitRule(orgId, currency,
                        SplitRule.DestinationType.valueOf(in.destinationType()),
                        resolveWallet(in, orgId, currency),
                        in.subVendorOrganizationId(),
                        SplitRule.RuleType.valueOf(in.ruleType()),
                        "PERCENTAGE".equals(in.ruleType()) ? in.bps() : null,
                        "FIXED".equals(in.ruleType()) ? in.fixedAmount() : null,
                        in.ordinal()))
                .toList();
        splitRules.saveAll(fresh);
        return splitRules.findByOrganizationIdAndCurrencyAndActiveTrueOrderByOrdinalAsc(orgId,
                currency);
    }

    public List<SplitRule> activeSet(UUID organizationId, String currency) {
        return splitRules
                .findByOrganizationIdAndCurrencyAndActiveTrueOrderByOrdinalAsc(organizationId,
                        currency);
    }

    private UUID resolveWallet(RuleInput in, UUID orgId, String currency) {
        return switch (in.destinationType()) {
            case "ESCROW" -> escrowWallet(orgId, currency, in.ordinal());
            case "AVAILABLE" -> availableWallet(in.subVendorOrganizationId(), currency,
                    in.ordinal());
            default -> null;
        };
    }

    private UUID escrowWallet(UUID orgId, String currency, int ruleNumber) {
        return wallets
                .findByOrganizationIdAndTypeAndCurrency(orgId, Wallet.WalletType.ESCROW, currency)
                .map(Wallet::getId)
                .orElseThrow(() -> invalid("no ESCROW wallet in " + currency, ruleNumber));
    }

    private UUID availableWallet(UUID vendorOrgId, String currency, int ruleNumber) {
        return wallets
                .findByOrganizationIdAndTypeAndCurrency(vendorOrgId, Wallet.WalletType.AVAILABLE,
                        currency)
                .map(Wallet::getId)
                .orElseThrow(() -> invalid("vendor has no AVAILABLE wallet in " + currency,
                        ruleNumber));
    }

    private static SplitRule.DestinationType parse(String value, int ruleNumber) {
        try {
            return SplitRule.DestinationType.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw invalid("unknown destination type", ruleNumber);
        }
    }

    private static SplitRule.RuleType parseType(String value, int ruleNumber) {
        try {
            return SplitRule.RuleType.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw invalid("unknown rule type", ruleNumber);
        }
    }

    private static ApiProblemException invalid(String reason, int ruleNumber) {
        return new ApiProblemException(ErrorCode.SPLIT_RULES_INVALID,
                "Split rule set is invalid: " + reason,
                Map.of("rule_number", ruleNumber));
    }
}
