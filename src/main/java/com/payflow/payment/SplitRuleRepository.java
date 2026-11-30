package com.payflow.payment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SplitRuleRepository extends JpaRepository<SplitRule, UUID> {

    List<SplitRule> findByOrganizationIdAndCurrencyAndActiveTrueOrderByOrdinalAsc(
            UUID organizationId, String currency);

    List<SplitRule> findByOrganizationIdAndCurrencyOrderByOrdinalAsc(UUID organizationId,
                                                                     String currency);

    Optional<SplitRule> findFirstByDestinationTypeAndRuleType(String destinationType,
                                                              String ruleType);
}
