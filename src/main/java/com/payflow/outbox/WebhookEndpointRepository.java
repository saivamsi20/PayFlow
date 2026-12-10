package com.payflow.outbox;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface WebhookEndpointRepository extends JpaRepository<WebhookEndpoint, UUID> {

    List<WebhookEndpoint> findByOrganizationIdAndStatus(UUID organizationId,
                                                        WebhookEndpoint.Status status);

    List<WebhookEndpoint> findByOrganizationId(UUID organizationId);

    List<WebhookEndpoint> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId);

    long countByOrganizationId(UUID organizationId);
}
