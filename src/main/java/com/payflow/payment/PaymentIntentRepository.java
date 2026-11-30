package com.payflow.payment;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentIntentRepository extends JpaRepository<PaymentIntent, UUID> {

    Optional<PaymentIntent> findByIdAndOrganizationId(UUID id, UUID organizationId);

    List<PaymentIntent> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId, Pageable page);

    @Query("""
            SELECT p FROM PaymentIntent p
            WHERE p.organizationId = :orgId
              AND (:state IS NULL OR p.state = :state)
            ORDER BY p.createdAt DESC
            """)
    List<PaymentIntent> pageByOrg(@Param("orgId") UUID orgId,
                                  @Param("state") PaymentIntent.State state, Pageable page);
}
