package com.payflow.outbox.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.outbox.WebhookEndpoint;
import com.payflow.outbox.WebhookEndpointService;
import com.payflow.security.UserAuthentication;
import com.payflow.tenancy.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * FR-5.1 / PRD 3.2 row 6: endpoint management returns the secret exactly
 * once (on create), never reflects it on list/update, validates the
 * status and chaos_mode enums and never leaks the encrypted secret blob.
 */
class WebhookEndpointsControllerTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final String URL = "https://hooks.example.com/payflow";
    private static final List<String> EVENTS = List.of("payment_intent.succeeded");

    private final WebhookEndpointService service = mock(WebhookEndpointService.class);
    private final WebhookEndpointsController controller = new WebhookEndpointsController(service);

    @BeforeEach
    void signInAsMerchantAdmin() {
        SecurityContextHolder.getContext().setAuthentication(
                new UserAuthentication(UUID.randomUUID(), ORG, Role.MERCHANT_ADMIN));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static WebhookEndpoint endpointWithTypes(String eventTypesJson) {
        return new WebhookEndpoint(ORG, URL, eventTypesJson, "secret-blob".getBytes());
    }

    @Test
    void createReturns201AndShowsTheSecretExactlyOnce() {
        WebhookEndpoint created = endpointWithTypes("[\"payment_intent.succeeded\"]");
        when(service.create(ORG, URL, EVENTS))
                .thenReturn(new WebhookEndpointService.CreatedEndpoint(created, "whsec_abc123"));

        ResponseEntity<Map<String, Object>> response = controller.create(
                new WebhookEndpointsController.CreateRequest(URL, EVENTS));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody())
                .containsEntry("secret", "whsec_abc123")
                .containsEntry("url", URL)
                .containsEntry("status", "ACTIVE")
                .containsEntry("chaos_mode", "NONE")
                .containsEntry("event_types", EVENTS);
    }

    @Test
    void listNeverReflectsTheSecretAndToleratesUnparseableEventTypes() {
        when(service.list(ORG)).thenReturn(List.of(endpointWithTypes("not-json-at-all")));

        List<Map<String, Object>> body = controller.list();

        assertThat(body).hasSize(1);
        assertThat(body.get(0))
                .doesNotContainKey("secret")
                .containsEntry("url", URL)
                .containsEntry("event_types", List.of());
    }

    @Test
    void updateParsesStatusAndChaosModeAndOmitsTheSecret() {
        WebhookEndpoint updated = endpointWithTypes("[\"payment_intent.succeeded\"]");
        updated.setStatus(WebhookEndpoint.Status.DISABLED);
        updated.setChaosMode(WebhookEndpoint.ChaosMode.FAIL_500);
        when(service.update(ORG, updated.getId(), WebhookEndpoint.Status.DISABLED,
                WebhookEndpoint.ChaosMode.FAIL_500, EVENTS)).thenReturn(updated);

        Map<String, Object> body = controller.update(updated.getId(),
                new WebhookEndpointsController.UpdateRequest("DISABLED", "FAIL_500", EVENTS));

        assertThat(body)
                .containsEntry("status", "DISABLED")
                .containsEntry("chaos_mode", "FAIL_500")
                .containsEntry("event_types", EVENTS)
                .doesNotContainKey("secret");
    }

    @Test
    void updateWithNullFieldsPassesNullsThroughToTheService() {
        WebhookEndpoint updated = endpointWithTypes("[]");
        when(service.update(eq(ORG), eq(updated.getId()), isNull(), isNull(), isNull()))
                .thenReturn(updated);

        Map<String, Object> body = controller.update(updated.getId(),
                new WebhookEndpointsController.UpdateRequest(null, null, null));

        assertThat(body).containsEntry("status", "ACTIVE");
    }

    @Test
    void unknownStatusIsRejectedAsValidationFailure() {
        assertThatThrownBy(() -> controller.update(UUID.randomUUID(),
                new WebhookEndpointsController.UpdateRequest("BOGUS", null, null)))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("status must be ACTIVE or DISABLED");
    }

    @Test
    void unknownChaosModeIsRejectedAsValidationFailure() {
        assertThatThrownBy(() -> controller.update(UUID.randomUUID(),
                new WebhookEndpointsController.UpdateRequest(null, "BOGUS", null)))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("chaos_mode must be NONE or FAIL_500");
    }
}
