package com.payflow.payment.controller;

import com.payflow.payment.PaymentIntent;
import com.payflow.payment.PaymentIntentService;
import com.payflow.payment.StateHistory;
import com.payflow.security.ApiKeyAuthentication;
import com.payflow.security.UserAuthentication;
import com.payflow.tenancy.Role;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FR-3 / FR-4.1: every mutating PaymentIntent endpoint forwards the
 * Idempotency-Key header to the service, reads follow the PRD 3.2 matrix
 * (ledger panels only for MA/FM/PA, FR-3.8) and the list endpoint
 * keyset-paginates with an optional state filter (PRD 6).
 */
class PaymentIntentControllerTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID INTENT_ID = UUID.randomUUID();

    private final PaymentIntentService service = mock(PaymentIntentService.class);
    private final PaymentIntentController controller = new PaymentIntentController(service);
    private final HttpServletRequest http = mock(HttpServletRequest.class);

    private PaymentIntent intent;

    @BeforeEach
    void signInAsMerchantAdminAndPrepareIntent() {
        SecurityContextHolder.getContext().setAuthentication(
                new UserAuthentication(UUID.randomUUID(), ORG, Role.MERCHANT_ADMIN));
        when(http.getHeader("Idempotency-Key")).thenReturn("idem-key-1");
        intent = new PaymentIntent(ORG, 5000L, "USD", "ref-1", null, "idem-key-1");
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createForwardsTheIdempotencyKeyAndReturns201() {
        Map<String, Object> view = Map.of("id", intent.getId().toString(), "state", "CREATED");
        when(service.create(ORG, 5000L, "USD", "ref-1", "idem-key-1")).thenReturn(intent);
        when(service.view(intent, List.of())).thenReturn(view);

        ResponseEntity<Map<String, Object>> response = controller.create(
                new PaymentIntentController.CreateRequest(5000L, "USD", "ref-1"), http);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isEqualTo(view);
    }

    @Test
    void authorizeForwardsThePaymentMethodTokenAndHistory() {
        List<StateHistory.Event> events =
                List.of(new StateHistory.Event("PAYMENT_INTENT.AUTHORIZED", Instant.now()));
        when(service.authorize(ORG, INTENT_ID, "tok-1", "idem-key-1")).thenReturn(intent);
        when(service.historyOf(intent.getId())).thenReturn(events);
        when(service.view(intent, events)).thenReturn(Map.of("state", "AUTHORIZED"));

        Map<String, Object> body = controller.authorize(INTENT_ID,
                new PaymentIntentController.AuthorizeRequest("tok-1"), http);

        assertThat(body).containsEntry("state", "AUTHORIZED");
    }

    @Test
    void captureSettleAndRefundAllForwardTheIdempotencyKey() {
        List<StateHistory.Event> events = List.of();
        when(service.capture(ORG, INTENT_ID, "idem-key-1")).thenReturn(intent);
        when(service.settle(ORG, INTENT_ID, "idem-key-1")).thenReturn(intent);
        when(service.refund(ORG, INTENT_ID, "idem-key-1")).thenReturn(intent);
        when(service.historyOf(intent.getId())).thenReturn(events);
        when(service.view(eq(intent), anyList())).thenReturn(Map.of("ok", true));

        assertThat(controller.capture(INTENT_ID, http)).containsEntry("ok", true);
        assertThat(controller.settle(INTENT_ID, http)).containsEntry("ok", true);
        assertThat(controller.refund(INTENT_ID, http)).containsEntry("ok", true);

        verify(service).capture(ORG, INTENT_ID, "idem-key-1");
        verify(service).settle(ORG, INTENT_ID, "idem-key-1");
        verify(service).refund(ORG, INTENT_ID, "idem-key-1");
    }

    @Test
    void detailShowsLedgerPanelsForMerchantAdmins() {
        when(service.detail(ORG, INTENT_ID, true)).thenReturn(Map.of("ledger", true));

        assertThat(controller.detail(INTENT_ID)).containsEntry("ledger", true);
    }

    @Test
    void detailHidesLedgerPanelsForDevelopers() {
        SecurityContextHolder.getContext().setAuthentication(
                new UserAuthentication(UUID.randomUUID(), ORG, Role.DEVELOPER));
        when(service.detail(ORG, INTENT_ID, false)).thenReturn(Map.of("ledger", false));

        assertThat(controller.detail(INTENT_ID)).containsEntry("ledger", false);
    }

    @Test
    void detailHidesLedgerPanelsForApiKeyCallers() {
        SecurityContextHolder.getContext().setAuthentication(
                new ApiKeyAuthentication(UUID.randomUUID(), ORG, false));
        when(service.detail(ORG, INTENT_ID, false)).thenReturn(Map.of("ledger", false));

        assertThat(controller.detail(INTENT_ID)).containsEntry("ledger", false);
    }

    @Test
    void listFiltersByStatePaginatesWithACursorAndBuildsTheNextCursor() {
        Instant cursorAt = Instant.parse("2026-12-12T00:00:00Z");
        UUID cursorId = UUID.randomUUID();
        List<PaymentIntent> rows = List.of(intent);
        when(service.pageForOrg(ORG, PaymentIntent.State.AUTHORIZED, cursorAt, cursorId,
                org.springframework.data.domain.PageRequest.of(0, 1))).thenReturn(rows);
        List<StateHistory.Event> events =
                List.of(new StateHistory.Event("PAYMENT_INTENT.CREATED", Instant.now()));
        when(service.historyOfAll(rows)).thenReturn(Map.of(intent.getId(), events));
        when(service.view(intent, events)).thenReturn(Map.of("id", intent.getId().toString()));

        Map<String, Object> body = controller.list("AUTHORIZED", 1,
                com.payflow.common.web.PageCursor.encode(cursorAt, cursorId));

        assertThat(body.get("next_cursor"))
                .isEqualTo(com.payflow.common.web.PageCursor.encode(intent.getCreatedAt(),
                        intent.getId()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        assertThat(items.get(0)).containsEntry("id", intent.getId().toString());
    }

    @Test
    void listWithoutStateOrCursorReturnsItemsWithANullCursor() {
        when(service.pageForOrg(eq(ORG), isNull(), isNull(), isNull(),
                eq(org.springframework.data.domain.PageRequest.of(0, 50))))
                .thenReturn(List.of(intent));
        when(service.historyOfAll(anyList())).thenReturn(Map.of());
        when(service.view(eq(intent), anyList())).thenReturn(Map.of("id", "x"));

        Map<String, Object> body = controller.list(null, 50, null);

        assertThat(body).containsEntry("next_cursor", null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        assertThat(items).hasSize(1);
    }

    @Test
    void listRejectsAnUnknownStateFilter() {
        assertThatThrownBy(() -> controller.list("BOGUS", 50, null))
                .isInstanceOf(com.payflow.common.error.ApiProblemException.class)
                .hasMessageContaining("state must be one of the six intent states");
    }
}
