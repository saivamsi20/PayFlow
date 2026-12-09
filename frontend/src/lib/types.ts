/**
 * PayFlow API contract types — generated from `openapi.yaml` (PRD 7.6 wire
 * contract, snake_case on the wire). Every field here is authoritative;
 * do not widen with `any`.
 */

export type Currency = "INR" | "USD";
export type PaymentState =
  | "CREATED"
  | "AUTHORIZED"
  | "CAPTURED"
  | "SETTLED"
  | "REFUNDED"
  | "FAILED";
export type Role =
  | "PLATFORM_ADMIN"
  | "MERCHANT_ADMIN"
  | "FINANCE_MANAGER"
  | "DEVELOPER";
export type AssignableRole = "MERCHANT_ADMIN" | "FINANCE_MANAGER" | "DEVELOPER";
export type WalletType = "ESCROW" | "AVAILABLE" | "PLATFORM_FEE";
export type EntryType = "DEBIT" | "CREDIT";
export type LedgerOperation = "CAPTURE" | "SETTLE" | "REFUND" | "WITHDRAWAL";
export type SplitRuleType = "PERCENTAGE" | "FIXED";
export type ApiKeyType = "PUBLISHABLE" | "SECRET";
export type ApiKeyStatus = "ACTIVE" | "REVOKED" | "EXPIRED";
export type ChaosMode = "NONE" | "FAIL_500";
export type EndpointStatus = "ACTIVE" | "DISABLED";
export type DeliveryStatus = "SUCCEEDED" | "RETRY_SCHEDULED" | "DEAD_LETTERED";
export type DeliveryError =
  | "TIMEOUT"
  | "CONNECTION_ERROR"
  | "HTTP_5XX"
  | "HTTP_4XX"
  | "REDIRECT"
  | "SIMULATED_500";
export type FindingType =
  | "BALANCE_MISMATCH"
  | "NEGATIVE_BALANCE"
  | "UNBALANCED_TRANSACTION";
export type RunStatus = "COMPLETED" | "COMPLETED_WITH_ANOMALIES" | "FAILED";
export type EventType =
  | "payment_intent.created"
  | "payment_intent.authorized"
  | "payment_intent.captured"
  | "payment_intent.settled"
  | "payment_intent.refunded"
  | "payment_intent.failed"
  | "wallet.withdrawal.completed";
export type EventFilter = EventType | "*";

export const PAYMENT_STATES: PaymentState[] = [
  "CREATED",
  "AUTHORIZED",
  "CAPTURED",
  "SETTLED",
  "REFUNDED",
  "FAILED",
];

export const EVENT_TYPES: EventType[] = [
  "payment_intent.created",
  "payment_intent.authorized",
  "payment_intent.captured",
  "payment_intent.settled",
  "payment_intent.refunded",
  "payment_intent.failed",
  "wallet.withdrawal.completed",
];

export const ERROR_CODES = [
  "VALIDATION_FAILED",
  "IDEMPOTENCY_KEY_REQUIRED",
  "UNAUTHENTICATED",
  "REFRESH_TOKEN_REUSED",
  "PAYMENT_DECLINED",
  "FORBIDDEN",
  "CHAOS_DISABLED",
  "NOT_FOUND",
  "INVALID_STATE_TRANSITION",
  "IDEMPOTENCY_IN_PROGRESS",
  "WALLET_BUSY",
  "CONCURRENT_MODIFICATION",
  "EMAIL_ALREADY_REGISTERED",
  "IDEMPOTENCY_KEY_REUSED",
  "INSUFFICIENT_BALANCE",
  "SPLIT_RULES_INVALID",
  "SPLIT_FIXED_EXCEEDS_AMOUNT",
  "CURRENCY_MISMATCH",
  "RATE_LIMITED",
  "INTERNAL_ERROR",
  "DEPENDENCY_UNAVAILABLE",
] as const;
/** Server codes + client-side synthetic codes (CLIENT_TIMEOUT, NETWORK_ERROR). */
export type ErrorCode =
  | (typeof ERROR_CODES)[number]
  | "CLIENT_TIMEOUT"
  | "NETWORK_ERROR";

/** RFC 7807 problem + PayFlow extensions (snake_case). */
export interface ProblemBody {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  code?: ErrorCode;
  correlation_id?: string | null;
  short_wallet_ids?: string[];
  rule_number?: number;
  current_state?: PaymentState;
  requested_state?: PaymentState;
  action?: string;
  payment_intent_id?: string;
  errors?: { field: string; message: string }[];
}

export interface JwtClaims {
  sub?: string;
  org?: string;
  role?: Role;
  exp?: number;
  iat?: number;
  iss?: string;
}

export interface TokenResponse {
  token_type: "Bearer";
  access_token: string;
  expires_in: number;
  refresh_token: string;
  refresh_expires_in: number;
}

/** FR-1.6: response of POST /v1/auth/verify-reset-otp (snake_case wire). */
export interface ResetOtpVerified {
  reset_token: string;
  expires_in: number;
}

export interface LoginRequest {
  email: string;
  password: string;
}

export interface CreateOrganizationRequest {
  name: string;
  owner_email: string;
  owner_password: string;
}

export interface Organization {
  id: string;
  parent_organization_id: string | null;
  name: string;
  kind: "PLATFORM" | "MERCHANT" | "SUB_VENDOR";
  created_at: string;
}

export interface User {
  id: string;
  organization_id: string;
  email: string;
  role: Role;
  created_at: string;
}

export interface UserPage {
  items: User[];
  next_cursor: string | null;
}

export interface CreateUserRequest {
  email: string;
  password: string;
  role: AssignableRole;
}

export interface OrganizationOnboardingResponse {
  organization: Organization;
  user: User;
  wallets: Wallet[];
}

export interface ApiKey {
  id: string;
  type: ApiKeyType;
  key_prefix: string;
  last4: string;
  status: ApiKeyStatus;
  expires_at: string | null;
  last_used_at: string | null;
  created_at: string;
}

export interface ApiKeyCreated extends ApiKey {
  key: string;
}

export interface ApiKeyRotated extends ApiKeyCreated {
  rotated_from_id: string;
  previous_key_expires_at: string;
}

export interface ApiKeyPage {
  items: ApiKey[];
  next_cursor: string | null;
}

export interface CreateApiKeyRequest {
  type: ApiKeyType;
}

export interface SplitLegSnapshot {
  rule_id: string;
  destination_wallet_id: string;
  destination_type: WalletType;
  rule_type: SplitRuleType;
  /** bps for PERCENTAGE, minor units for FIXED. */
  value: number;
}

export interface StateHistoryEntry {
  from: PaymentState | null;
  to: PaymentState;
  action: "create" | "authorize" | "capture" | "settle" | "refund";
  at: string;
}

export interface PaymentIntent {
  id: string;
  organization_id: string;
  amount: number;
  currency: Currency;
  state: PaymentState;
  merchant_reference: string | null;
  split_snapshot: SplitLegSnapshot[];
  state_history: StateHistoryEntry[];
  created_at: string;
  updated_at: string;
}

export interface PaymentIntentPage {
  items: PaymentIntent[];
  next_cursor: string | null;
}

export interface CreatePaymentIntentRequest {
  amount: number;
  currency: Currency;
  merchant_reference?: string | null;
}

export interface AuthorizeRequest {
  payment_method_token: "pm_test_approve" | "pm_test_decline";
}

export interface Wallet {
  id: string;
  type: WalletType;
  currency: Currency;
  cached_balance: number;
}

/** Admin variant adds the owning organization (AdminController wire format). */
export interface AdminWallet extends Wallet {
  organization_id: string;
}

export interface LedgerEntry {
  id: string;
  transaction_group_id: string;
  entry_seq: number;
  entry_type: EntryType;
  amount: number;
  currency: Currency;
  operation: LedgerOperation;
  payment_intent_id: string | null;
  reverses_transaction_group_id: string | null;
  created_at: string;
}

export interface LedgerPage {
  items: LedgerEntry[];
  next_cursor: string | null;
}

export interface WithdrawalRequest {
  amount: number;
  currency: Currency;
}

export interface Withdrawal {
  transaction_group_id: string;
  wallet_id: string;
  amount: number;
  currency: Currency;
  balance_after: number | null;
  created_at: string;
}

export interface SplitRuleItem {
  destination_type: WalletType;
  sub_vendor_organization_id?: string | null;
  rule_type: SplitRuleType;
  value: number;
}

export interface SplitRule {
  id: string;
  destination_type: WalletType;
  destination_wallet_id: string;
  rule_type: SplitRuleType;
  value: number;
  status: "ACTIVE" | "INACTIVE";
}

export interface SplitRuleSet {
  currency: Currency;
  rules: SplitRule[];
}

export interface ReplaceSplitRulesRequest {
  currency: Currency;
  rules: SplitRuleItem[];
}

export interface CreateWebhookEndpointRequest {
  url: string;
  event_types: EventFilter[];
}

export interface UpdateWebhookEndpointRequest {
  status?: EndpointStatus;
  chaos_mode?: ChaosMode;
  event_types?: EventFilter[];
}

export interface WebhookEndpoint {
  id: string;
  url: string;
  event_types: string[];
  status: EndpointStatus;
  chaos_mode: ChaosMode;
  created_at: string;
}

export interface WebhookEndpointCreated extends WebhookEndpoint {
  secret: string;
}

export interface WebhookDelivery {
  id: string;
  event_id: string;
  event_type: EventType;
  endpoint_id: string;
  chain_id: string;
  attempt_number: number;
  status: DeliveryStatus;
  http_status: number | null;
  error: DeliveryError | null;
  duration_ms: number;
  next_attempt_at: string | null;
  replayed_from_id: string | null;
  created_at: string;
}

export interface WebhookDeliveryPage {
  items: WebhookDelivery[];
  next_cursor: string | null;
}

export interface WebhookDeliveryDetail extends WebhookDelivery {
  request_headers: Record<string, string>;
  payload: WebhookEvent;
}

export interface ReplayResponse {
  new_chain_id: string;
  replayed_from_id: string;
  scheduled_at: string;
}

export interface WebhookEvent {
  id: string;
  type: EventType;
  created_at: string;
  organization_id: string;
  data: PaymentIntent | Withdrawal;
}

export interface ReconciliationRun {
  id: number;
  started_at: string;
  finished_at: string | null;
  wallets_checked: number;
  transactions_checked: number | null;
  anomalies_found: number;
  status: RunStatus;
}

export interface ReconciliationRunPage {
  items: ReconciliationRun[];
  next_cursor: string | null;
}

export interface ReconciliationFinding {
  id: string;
  finding_type: FindingType;
  organization_id: string | null;
  wallet_id: string | null;
  transaction_group_id: string | null;
  expected: number;
  actual: number;
  delta: number;
  created_at: string;
}

export interface ReconciliationFindingPage {
  items: ReconciliationFinding[];
  next_cursor: string | null;
}

export interface VolumePoint {
  date: string;
  currency: Currency;
  payment_count: number;
  captured_amount: number;
}

export interface AnalyticsOverview {
  range: "7d" | "30d";
  volume_by_day: VolumePoint[];
  counts_by_state: Record<PaymentState, number>;
  split_distribution: {
    destination_type: WalletType;
    currency: Currency;
    amount: number;
  }[];
  /** Omitted for DEVELOPER — UI never invents it (FR-7 role safety). */
  wallet_balances?: Wallet[];
  latest_reconciliation: {
    run_id: number;
    status: RunStatus;
    anomalies_found: number;
    finished_at: string | null;
  } | null;
}

export interface Health {
  status: "UP" | "DOWN";
  components?: Record<string, { status: "UP" | "DOWN" }>;
}

export interface CursorPage<T> {
  items: T[];
  next_cursor: string | null;
}
