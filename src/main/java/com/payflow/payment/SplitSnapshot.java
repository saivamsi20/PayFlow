package com.payflow.payment;

import com.payflow.common.json.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The immutable split snapshot stored on a PaymentIntent at creation
 * (FR-3.1) and used for capture/settle/refund leg computation (FR-3.4).
 */
public record SplitSnapshot(List<Leg> legs) {

    public record Leg(String destinationType, UUID destinationWalletId,
                      UUID subVendorOrganizationId, String ruleType, Integer bps,
                      Long fixedAmount, int ordinal) {
    }

    public static SplitSnapshot of(List<SplitRule> rules) {
        List<Leg> legs = rules.stream()
                .map(r -> new Leg(r.getDestinationType().name(), r.getDestinationWalletId(),
                        r.getSubVendorOrganizationId(), r.getRuleType().name(), r.getBps(),
                        r.getFixedAmount(), r.getOrdinal()))
                .toList();
        return new SplitSnapshot(legs);
    }

    public String toJson() {
        return Json.write(this);
    }

    public static SplitSnapshot fromJson(String json) {
        return Json.read(json, SplitSnapshot.class);
    }

    /** FR-3.4 computed leg ready for posting. */
    public record ComputedLeg(Leg source, UUID walletId, long amount) {
    }

    /**
     * FR-3.4 order: subtract FIXED legs; floor(R * bps / 10000) for each
     * non-escrow percentage leg; the ESCROW leg receives R minus the sum of
     * non-escrow percentage legs (rounding dust lands in escrow); legs of 0
     * are dropped. Pure integer arithmetic.
     */
    public ComputedSplit compute(long amount) {
        long fixedTotal = legs.stream()
                .filter(l -> "FIXED".equals(l.ruleType()))
                .mapToLong(Leg::fixedAmount)
                .sum();
        if (fixedTotal >= amount) {
            throw new IllegalArgumentException("SPLIT_FIXED_EXCEEDS_AMOUNT");
        }
        long remainder = amount - fixedTotal;

        List<ComputedLeg> computed = new ArrayList<>();
        long escrowAmount = remainder;
        for (Leg leg : legs) {
            if ("PERCENTAGE".equals(leg.ruleType()) && !"ESCROW".equals(leg.destinationType())) {
                long legAmount = remainder * leg.bps() / 10_000;
                escrowAmount -= legAmount;
                if (legAmount > 0) {
                    computed.add(new ComputedLeg(leg, leg.destinationWalletId(), legAmount));
                }
            }
        }
        if (escrowAmount > 0) {
            UUID escrowWallet = legs.stream()
                    .filter(l -> "ESCROW".equals(l.destinationType()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Missing ESCROW leg"))
                    .destinationWalletId();
            computed.add(new ComputedLeg(
                    legs.stream().filter(l -> "ESCROW".equals(l.destinationType())).findFirst().get(),
                    escrowWallet, escrowAmount));
        }
        for (Leg leg : legs) {
            if ("FIXED".equals(leg.ruleType()) && leg.fixedAmount() > 0) {
                computed.add(new ComputedLeg(leg, leg.destinationWalletId(), leg.fixedAmount()));
            }
        }
        return new ComputedSplit(fixedTotal, List.of(computed.toArray(new ComputedLeg[0])));
    }

    public record ComputedSplit(long fixedTotal, List<ComputedLeg> legs) {
        public long totalCredits() {
            return legs.stream().mapToLong(ComputedLeg::amount).sum();
        }
    }
}
