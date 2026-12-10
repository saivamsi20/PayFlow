package com.payflow.payment;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FR-3.4 split arithmetic — the worked examples of PRD checklist point 3,
 * verified here against the production calculator itself.
 */
class SplitCalculatorTest {

    private static SplitSnapshot snapshot(int feeBps, int vendorBps, int escrowBps) {
        return new SplitSnapshot(List.of(
                new SplitSnapshot.Leg(null, "PLATFORM_FEE", null, null, "PERCENTAGE", feeBps, null, 1),
                new SplitSnapshot.Leg(null, "AVAILABLE", UUID.randomUUID(), UUID.randomUUID(),
                        "PERCENTAGE", vendorBps, null, 2),
                new SplitSnapshot.Leg(null, "ESCROW", UUID.randomUUID(), null,
                        "PERCENTAGE", escrowBps, null, 3)));
    }

    private static Map<String, Long> byDestination(SplitSnapshot.ComputedSplit split) {
        return split.legs().stream().collect(Collectors.groupingBy(
                leg -> leg.source().destinationType(),
                Collectors.summingLong(SplitSnapshot.ComputedLeg::amount)));
    }

    @Test
    void workedExample100000SplitsInto2000_10000_88000() {
        SplitSnapshot.ComputedSplit split = snapshot(200, 1000, 8800).compute(100000);
        Map<String, Long> legs = byDestination(split);
        assertThat(legs.get("PLATFORM_FEE")).isEqualTo(2000);
        assertThat(legs.get("AVAILABLE")).isEqualTo(10000);
        assertThat(legs.get("ESCROW")).isEqualTo(88000);
        assertThat(split.totalCredits()).isEqualTo(100000);
    }

    @Test
    void roundingExample10001PutsDustInEscrow() {
        SplitSnapshot.ComputedSplit split = snapshot(200, 1000, 8800).compute(10001);
        Map<String, Long> legs = byDestination(split);
        assertThat(legs.get("PLATFORM_FEE")).isEqualTo(200);
        assertThat(legs.get("AVAILABLE")).isEqualTo(1000);
        assertThat(legs.get("ESCROW")).isEqualTo(8801);
        assertThat(split.totalCredits()).isEqualTo(10001);
    }

    @Test
    void tinyAmountDropsZeroFeeLegButKeepsEscrowWhole() {
        SplitSnapshot.ComputedSplit split = snapshot(100, 100, 9800).compute(99);
        Map<String, Long> legs = byDestination(split);
        assertThat(legs.get("PLATFORM_FEE")).isNull();      // floor(99*100/10000)=0, dropped
        assertThat(legs.get("ESCROW")).isEqualTo(99);        // remainder stays whole
        assertThat(split.totalCredits()).isEqualTo(99);
    }

    @Test
    void fixedLegsSubtractBeforePercentages() {
        UUID vendorWallet = UUID.randomUUID();
        UUID vendorOrg = UUID.randomUUID();
        SplitSnapshot snapshot = new SplitSnapshot(List.of(
                new SplitSnapshot.Leg(null, "PLATFORM_FEE", null, null, "PERCENTAGE", 200, null, 1),
                new SplitSnapshot.Leg(null, "AVAILABLE", vendorWallet, vendorOrg, "FIXED", null, 500L, 2),
                new SplitSnapshot.Leg(null, "ESCROW", UUID.randomUUID(), null, "PERCENTAGE", 9800, null, 3)));
        SplitSnapshot.ComputedSplit split = snapshot.compute(10000);
        Map<String, Long> legs = byDestination(split);
        assertThat(legs.get("AVAILABLE")).isEqualTo(500);
        assertThat(legs.get("PLATFORM_FEE")).isEqualTo((10000 - 500) * 200 / 10000); // 190
        assertThat(legs.get("ESCROW")).isEqualTo(10000 - 500 - 190);
        assertThat(split.totalCredits()).isEqualTo(10000);
    }

    @Test
    void fixedTotalAtLeastAmountIsRejected() {
        SplitSnapshot snapshot = new SplitSnapshot(List.of(
                new SplitSnapshot.Leg(null, "PLATFORM_FEE", null, null, "PERCENTAGE", 200, null, 1),
                new SplitSnapshot.Leg(null, "AVAILABLE", UUID.randomUUID(), UUID.randomUUID(),
                        "FIXED", null, 500L, 2),
                new SplitSnapshot.Leg(null, "ESCROW", UUID.randomUUID(), null, "PERCENTAGE", 9800, null, 3)));
        assertThatThrownBy(() -> snapshot.compute(300))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SPLIT_FIXED_EXCEEDS_AMOUNT");
    }

    @Test
    void escrowLegAlwaysReceivesAtLeastOneMinorUnit() {
        // percentages sum to 10000 with escrow >= 1 bps: dust can never
        // erase the escrow leg (verification report, point 3)
        for (int amount = 1; amount <= 5000; amount++) {
            SplitSnapshot.ComputedSplit split = snapshot(9900, 90, 10).compute(amount);
            Map<String, Long> legs = byDestination(split);
            assertThat(legs.get("ESCROW")).isGreaterThanOrEqualTo(1);
            assertThat(split.totalCredits()).isEqualTo(amount);
        }
    }

    @Test
    void platformFeeLegCarriesNoWalletUntilCaptureResolvesIt() {
        SplitSnapshot.ComputedSplit split = snapshot(200, 1000, 8800).compute(100000);
        SplitSnapshot.ComputedLeg feeLeg = split.legs().stream()
                .filter(l -> "PLATFORM_FEE".equals(l.source().destinationType()))
                .findFirst().orElseThrow();
        // the DDL forbids a wallet on PLATFORM_FEE rules, so the snapshot leg has none
        assertThat(feeLeg.walletId()).isNull();
        assertThat(feeLeg.amount()).isEqualTo(2000);
    }

    @Test
    void resolvePlatformFeeRoutesTheFeeLegToThePlatformWalletAndKeepsTheRest() {
        SplitSnapshot.ComputedSplit split = snapshot(200, 1000, 8800).compute(100000);
        UUID platformWallet = UUID.randomUUID();

        SplitSnapshot.ComputedSplit resolved = split.resolvePlatformFee(platformWallet);

        assertThat(resolved.legs()).hasSize(3);
        assertThat(resolved.totalCredits()).isEqualTo(100000);
        SplitSnapshot.ComputedLeg feeLeg = resolved.legs().stream()
                .filter(l -> "PLATFORM_FEE".equals(l.source().destinationType()))
                .findFirst().orElseThrow();
        assertThat(feeLeg.walletId()).isEqualTo(platformWallet);
        assertThat(feeLeg.amount()).isEqualTo(2000);
        // ESCROW and AVAILABLE legs are untouched
        assertThat(resolved.legs().stream()
                .filter(l -> !"PLATFORM_FEE".equals(l.source().destinationType()))
                .map(SplitSnapshot.ComputedLeg::walletId))
                .containsExactlyInAnyOrderElementsOf(split.legs().stream()
                        .filter(l -> !"PLATFORM_FEE".equals(l.source().destinationType()))
                        .map(SplitSnapshot.ComputedLeg::walletId).toList());
        // every leg now names a wallet, so lock ordering never sees a null
        assertThat(resolved.walletIds()).hasSize(3).doesNotContainNull();
    }

    @Test
    void resolvePlatformFeeWithoutAPlatformWalletIsRejected() {
        SplitSnapshot.ComputedSplit split = snapshot(200, 1000, 8800).compute(100000);
        assertThatThrownBy(() -> split.resolvePlatformFee(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PLATFORM_FEE");
    }

    @Test
    void aNonFeeLegWithoutAWalletFailsFastInsteadOfNpeInLockOrdering() {
        SplitSnapshot corrupted = new SplitSnapshot(List.of(
                new SplitSnapshot.Leg(null, "PLATFORM_FEE", null, null, "PERCENTAGE", 200, null, 1),
                new SplitSnapshot.Leg(null, "AVAILABLE", null, UUID.randomUUID(), "PERCENTAGE", 1000, null, 2),
                new SplitSnapshot.Leg(null, "ESCROW", UUID.randomUUID(), null, "PERCENTAGE", 8800, null, 3)));
        SplitSnapshot.ComputedSplit split = corrupted.compute(100000);
        assertThatThrownBy(() -> split.resolvePlatformFee(UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AVAILABLE");
    }
}
