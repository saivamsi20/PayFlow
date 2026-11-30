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
                new SplitSnapshot.Leg("PLATFORM_FEE", null, null, "PERCENTAGE", feeBps, null, 1),
                new SplitSnapshot.Leg("AVAILABLE", UUID.randomUUID(), UUID.randomUUID(),
                        "PERCENTAGE", vendorBps, null, 2),
                new SplitSnapshot.Leg("ESCROW", UUID.randomUUID(), null,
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
                new SplitSnapshot.Leg("PLATFORM_FEE", null, null, "PERCENTAGE", 200, null, 1),
                new SplitSnapshot.Leg("AVAILABLE", vendorWallet, vendorOrg, "FIXED", null, 500L, 2),
                new SplitSnapshot.Leg("ESCROW", UUID.randomUUID(), null, "PERCENTAGE", 9800, null, 3)));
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
                new SplitSnapshot.Leg("PLATFORM_FEE", null, null, "PERCENTAGE", 200, null, 1),
                new SplitSnapshot.Leg("AVAILABLE", UUID.randomUUID(), UUID.randomUUID(),
                        "FIXED", null, 500L, 2),
                new SplitSnapshot.Leg("ESCROW", UUID.randomUUID(), null, "PERCENTAGE", 9800, null, 3)));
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
}
