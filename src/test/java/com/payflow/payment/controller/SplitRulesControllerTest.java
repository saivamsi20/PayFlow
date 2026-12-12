package com.payflow.payment.controller;

import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.payment.SplitRule;
import com.payflow.payment.SplitRuleService;
import com.payflow.security.UserAuthentication;
import com.payflow.tenancy.OrganizationRepository;
import com.payflow.tenancy.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FR-3.3 / PRD 3.2 row 3: split rule sets are replaceable and readable by
 * MERCHANT_ADMIN, FINANCE_MANAGER and PLATFORM_ADMIN only; PLATFORM_ADMIN
 * may pass an explicit organization_id while everyone else is pinned to
 * their own organization. The PLATFORM_FEE wallet destination is resolved
 * at read time (FR-3.3 rule 2) and percentages are reported in bps while
 * fixed rules report their minor-unit amount.
 */
class SplitRulesControllerTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID PLATFORM_ORG = UUID.randomUUID();

    private final SplitRuleService service = mock(SplitRuleService.class);
    private final WalletRepository wallets = mock(WalletRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final SplitRulesController controller =
            new SplitRulesController(service, wallets, organizations);

    private Wallet feeWallet;

    @BeforeEach
    void signInAsMerchantAdmin() {
        SecurityContextHolder.getContext().setAuthentication(
                new UserAuthentication(UUID.randomUUID(), ORG, Role.MERCHANT_ADMIN));
        when(organizations.findPlatformOrganizationId()).thenReturn(Optional.of(PLATFORM_ORG));
        feeWallet = new Wallet(PLATFORM_ORG, Wallet.WalletType.PLATFORM_FEE, "USD");
        when(wallets.findByOrganizationIdAndTypeAndCurrency(
                PLATFORM_ORG, Wallet.WalletType.PLATFORM_FEE, "USD"))
                .thenReturn(Optional.of(feeWallet));
        when(wallets.findByOrganizationIdAndTypeAndCurrency(
                PLATFORM_ORG, Wallet.WalletType.PLATFORM_FEE, "EUR"))
                .thenReturn(Optional.empty());
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static SplitRule rule(SplitRule.DestinationType type, UUID destinationWalletId,
                                  SplitRule.RuleType ruleType, Integer bps, Long fixedAmount) {
        return new SplitRule(ORG, "USD", type, destinationWalletId, null, ruleType,
                bps, fixedAmount, 0);
    }

    @Test
    void replaceMapsEveryDestinationAndValueVariant() {
        SplitRule escrowPercent = rule(SplitRule.DestinationType.ESCROW, UUID.randomUUID(),
                SplitRule.RuleType.PERCENTAGE, 250, null);
        SplitRule platformFeeFixed = rule(SplitRule.DestinationType.PLATFORM_FEE, null,
                SplitRule.RuleType.FIXED, null, 500L);
        SplitRule inactiveVendorPercent = mock(SplitRule.class);
        when(inactiveVendorPercent.getId()).thenReturn(UUID.randomUUID());
        when(inactiveVendorPercent.getDestinationType()).thenReturn(SplitRule.DestinationType.AVAILABLE);
        when(inactiveVendorPercent.getDestinationWalletId()).thenReturn(null);
        when(inactiveVendorPercent.getRuleType()).thenReturn(SplitRule.RuleType.PERCENTAGE);
        when(inactiveVendorPercent.getBps()).thenReturn(0);
        when(inactiveVendorPercent.isActive()).thenReturn(false);
        List<SplitRule> updated = List.of(escrowPercent, platformFeeFixed, inactiveVendorPercent);
        List<SplitRuleService.WireInput> wire = List.of(
                new SplitRuleService.WireInput("ESCROW", null, "PERCENTAGE", 250L),
                new SplitRuleService.WireInput("PLATFORM_FEE", null, "FIXED", 500L));
        when(service.replaceFromWire(ORG, Role.MERCHANT_ADMIN, null, "USD", wire))
                .thenReturn(updated);

        ResponseEntity<Map<String, Object>> response = controller.replace(
                new SplitRulesController.ReplaceRequest("USD", wire), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("currency", "USD");
        List<Map<String, Object>> rules = castRules(response.getBody().get("rules"));
        assertThat(rules).hasSize(3);
        assertThat(rules.get(0))
                .containsEntry("destination_type", "ESCROW")
                .containsEntry("destination_wallet_id",
                        escrowPercent.getDestinationWalletId().toString())
                .containsEntry("value", 250L)
                .containsEntry("status", "ACTIVE");
        assertThat(rules.get(1))
                .containsEntry("destination_type", "PLATFORM_FEE")
                .containsEntry("destination_wallet_id", feeWallet.getId().toString())
                .containsEntry("value", 500L)
                .containsEntry("status", "ACTIVE");
        assertThat(rules.get(2))
                .containsEntry("destination_type", "AVAILABLE")
                .containsEntry("destination_wallet_id", null)
                .containsEntry("status", "INACTIVE");
    }

    @Test
    void platformAdminMayReadAnotherOrganizationRuleSet() {
        SecurityContextHolder.getContext().setAuthentication(
                new UserAuthentication(UUID.randomUUID(), PLATFORM_ORG, Role.PLATFORM_ADMIN));
        UUID requested = UUID.randomUUID();
        when(service.activeSet(requested, "USD")).thenReturn(List.of(
                rule(SplitRule.DestinationType.ESCROW, UUID.randomUUID(),
                        SplitRule.RuleType.PERCENTAGE, 100, null)));

        Map<String, Object> body = controller.get("USD", requested);

        assertThat(body).containsEntry("currency", "USD");
        List<Map<String, Object>> rules = castRules(body.get("rules"));
        assertThat(rules).hasSize(1);
        assertThat(rules.get(0)).containsEntry("value", 100L);
    }

    @Test
    void nonPlatformRolesArePinnedToTheirOwnOrganization() {
        UUID requested = UUID.randomUUID();
        when(service.activeSet(ORG, "USD")).thenReturn(List.of());

        Map<String, Object> body = controller.get("USD", requested);

        assertThat(body).containsEntry("currency", "USD");
        assertThat(castRules(body.get("rules"))).isEmpty();
    }

    @Test
    void platformAdminWithoutAnExplicitOrganizationReadsItsOwn() {
        SecurityContextHolder.getContext().setAuthentication(
                new UserAuthentication(UUID.randomUUID(), PLATFORM_ORG, Role.PLATFORM_ADMIN));
        when(service.activeSet(PLATFORM_ORG, "USD")).thenReturn(List.of());

        Map<String, Object> body = controller.get("USD", null);

        assertThat(body).containsEntry("currency", "USD");
    }

    @Test
    void aMissingPlatformFeeWalletLeavesTheDestinationNull() {
        when(service.activeSet(ORG, "EUR")).thenReturn(List.of(
                rule(SplitRule.DestinationType.PLATFORM_FEE, null,
                        SplitRule.RuleType.FIXED, null, 750L)));

        Map<String, Object> body = controller.get("EUR", null);

        List<Map<String, Object>> rules = castRules(body.get("rules"));
        assertThat(rules.get(0))
                .containsEntry("destination_wallet_id", null)
                .containsEntry("value", 750L);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castRules(Object rules) {
        return (List<Map<String, Object>>) rules;
    }
}
