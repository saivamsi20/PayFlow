"use client";

/**
 * Typed API surface — one function per openapi.yaml operation (§6.4).
 * All data fetching goes through `request()` from api.ts; no raw fetch here
 * outside the auth module (lint rule).
 */
import { request } from "./api";
import {
  AnalyticsOverview,
  ApiKey,
  ApiKeyCreated,
  ApiKeyPage,
  ApiKeyRotated,
  AdminWallet,
  AuthorizeRequest,
  CreateApiKeyRequest,
  CreatePaymentIntentRequest,
  CreateWebhookEndpointRequest,
  CreateUserRequest,
  CursorPage,
  Health,
  LedgerEntry,
  LedgerPage,
  LoginRequest,
  OrganizationOnboardingResponse,
  PaymentIntent,
  PaymentIntentPage,
  ReconciliationFindingPage,
  ReconciliationRun,
  ReconciliationRunPage,
  ReplaceSplitRulesRequest,
  ReplayResponse,
  SplitRuleSet,
  TokenResponse,
  UpdateWebhookEndpointRequest,
  User,
  UserPage,
  Wallet,
  WebhookDelivery,
  WebhookDeliveryDetail,
  WebhookDeliveryPage,
  WebhookEndpoint,
  WebhookEndpointCreated,
  Withdrawal,
  WithdrawalRequest,
  EventFilter,
  DeliveryStatus,
  PaymentState,
  Currency,
} from "./types";
import { API_BASE } from "./auth";

// ---- auth (direct fetch in auth store; refresh handled there) -------------
export const authApi = {
  login(body: LoginRequest): Promise<TokenResponse> {
    return fetch(`${API_BASE}/v1/auth/login`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    }).then(async (res) => {
      if (!res.ok) throw Object.assign(new Error("login failed"), { status: res.status });
      return (await res.json()) as TokenResponse;
    });
  },
};

// ---- organizations --------------------------------------------------------
export function createOrganization(
  body: import("./types").CreateOrganizationRequest,
): Promise<OrganizationOnboardingResponse> {
  return request("/v1/organizations", { method: "POST", body });
}

export function createSubVendor(
  orgId: string,
  body: import("./types").CreateOrganizationRequest,
): Promise<OrganizationOnboardingResponse> {
  return request(`/v1/organizations/${orgId}/sub-vendors`, { method: "POST", body });
}

// ---- users ----------------------------------------------------------------
export function listUsers(query?: { limit?: number; cursor?: string }) {
  return request<UserPage>("/v1/users", { query, retryInProgress: false });
}
export function createUser(body: CreateUserRequest): Promise<User> {
  return request("/v1/users", { method: "POST", body });
}

// ---- api keys -------------------------------------------------------------
export function listApiKeys(query?: { limit?: number; cursor?: string }) {
  return request<ApiKeyPage>("/v1/api-keys", { query });
}
export function createApiKey(body: CreateApiKeyRequest): Promise<ApiKeyCreated> {
  return request("/v1/api-keys", { method: "POST", body });
}
export function rotateApiKey(id: string): Promise<ApiKeyRotated> {
  return request(`/v1/api-keys/${id}/rotate`, { method: "POST", body: {} });
}
export function revokeApiKey(id: string): Promise<void> {
  return request(`/v1/api-keys/${id}`, { method: "DELETE" });
}

// ---- payment intents ------------------------------------------------------
export function listPayments(query?: {
  state?: PaymentState | undefined;
  limit?: number;
  cursor?: string;
}) {
  return request<PaymentIntentPage>("/v1/payment-intents", { query });
}
export function getPayment(id: string): Promise<PaymentIntent> {
  return request(`/v1/payment-intents/${id}`);
}
export function createPayment(body: CreatePaymentIntentRequest): Promise<PaymentIntent> {
  return request("/v1/payment-intents", {
    method: "POST",
    body,
    idempotencyScope: `create:${Date.now()}`,
    retryInProgress: true,
  });
}
export function authorizePayment(
  id: string,
  body: AuthorizeRequest,
): Promise<PaymentIntent> {
  return request(`/v1/payment-intents/${id}/authorize`, {
    method: "POST",
    body,
    idempotencyScope: `authorize:${id}`,
    retryInProgress: true,
  });
}
export function capturePayment(id: string): Promise<PaymentIntent> {
  return request(`/v1/payment-intents/${id}/capture`, {
    method: "POST",
    body: {},
    idempotencyScope: `capture:${id}`,
    retryInProgress: true,
  });
}
export function settlePayment(id: string): Promise<PaymentIntent> {
  return request(`/v1/payment-intents/${id}/settle`, {
    method: "POST",
    body: {},
    idempotencyScope: `settle:${id}`,
    retryInProgress: true,
  });
}
export function refundPayment(id: string): Promise<PaymentIntent> {
  return request(`/v1/payment-intents/${id}/refund`, {
    method: "POST",
    body: {},
    idempotencyScope: `refund:${id}`,
    retryInProgress: true,
  });
}

// ---- wallets & ledger -----------------------------------------------------
export function listWallets(): Promise<Wallet[]> {
  return request("/v1/wallets");
}
export function getLedger(
  walletId: string,
  query?: {
    from?: string;
    to?: string;
    payment_intent_id?: string;
    limit?: number;
    cursor?: string;
  },
) {
  return request<LedgerPage>(`/v1/wallets/${walletId}/ledger`, { query });
}
export function withdraw(
  walletId: string,
  body: WithdrawalRequest,
): Promise<Withdrawal> {
  return request(`/v1/wallets/${walletId}/withdrawals`, {
    method: "POST",
    body,
    idempotencyScope: `withdraw:${walletId}:${Date.now()}`,
    retryInProgress: true,
  });
}

// ---- split rules ----------------------------------------------------------
export function getSplitRules(currency: Currency): Promise<SplitRuleSet> {
  return request("/v1/split-rules", { query: { currency } });
}
export function replaceSplitRules(body: ReplaceSplitRulesRequest): Promise<void> {
  return request("/v1/split-rules", { method: "PUT", body });
}

// ---- admin (PLATFORM_ADMIN, read-only) ------------------------------------
export function adminListPayments(query?: {
  organization_id?: string;
  state?: PaymentState;
  limit?: number;
  cursor?: string;
}) {
  return request<PaymentIntentPage>("/v1/admin/payment-intents", { query });
}
export function adminListWallets(query?: { organization_id?: string }) {
  return request<AdminWallet[]>("/v1/admin/wallets", { query });
}
export function adminGetWalletLedger(
  walletId: string,
  query?: { limit?: number; cursor?: string },
) {
  return request<LedgerPage>(`/v1/admin/wallets/${walletId}/ledger`, { query });
}
export function adminReplaceSplitRules(
  orgId: string,
  body: ReplaceSplitRulesRequest,
): Promise<void> {
  return request(`/v1/admin/organizations/${orgId}/split-rules`, {
    method: "PUT",
    body,
  });
}

// ---- webhooks -------------------------------------------------------------
export function listWebhookEndpoints(): Promise<WebhookEndpoint[]> {
  return request("/v1/webhooks/endpoints");
}
export function createWebhookEndpoint(
  body: CreateWebhookEndpointRequest,
): Promise<WebhookEndpointCreated> {
  return request("/v1/webhooks/endpoints", { method: "POST", body });
}
export function updateWebhookEndpoint(
  id: string,
  body: UpdateWebhookEndpointRequest,
): Promise<WebhookEndpoint> {
  return request(`/v1/webhooks/endpoints/${id}`, { method: "PATCH", body });
}
export function listDeliveries(query?: {
  status?: DeliveryStatus;
  event_type?: EventFilter;
  endpoint_id?: string;
  limit?: number;
  cursor?: string;
}) {
  return request<WebhookDeliveryPage>("/v1/webhooks/deliveries", { query });
}
export function getDelivery(id: string): Promise<WebhookDeliveryDetail> {
  return request(`/v1/webhooks/deliveries/${id}`);
}
export function replayDelivery(id: string): Promise<ReplayResponse> {
  return request(`/v1/webhooks/deliveries/${id}/retry`, { method: "POST", body: {} });
}

// ---- reconciliation -------------------------------------------------------
export function listReconRuns(query?: { limit?: number; cursor?: string }) {
  return request<ReconciliationRunPage>("/v1/reconciliation/runs", { query });
}
export function listReconFindings(runId: number, query?: { limit?: number; cursor?: string }) {
  return request<ReconciliationFindingPage>(
    `/v1/reconciliation/runs/${runId}/findings`,
    { query },
  );
}

// ---- analytics & health ---------------------------------------------------
export function getAnalyticsOverview(query: { range: "7d" | "30d" }) {
  return request<AnalyticsOverview>("/v1/analytics/overview", { query });
}
export async function getHealth(): Promise<Health> {
  return request<Health>("/actuator/health");
}

export type { CursorPage, ApiKey, LedgerEntry, PaymentIntent, Wallet };
