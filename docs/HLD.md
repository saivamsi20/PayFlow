# PayFlow — High-Level Design (HLD)

| Field | Value |
|---|---|
| Product | PayFlow — multi-tenant split-payment SaaS (test mode only) |
| PRD | PayFlow PRD v1.0, 2026-11-23 ("Approved for Engineering") |
| Gate | Section 9 six-point sign-off: **PASS** (see `VERIFICATION.md`) |
| Version | 1.0 — 2026-11-30 |
| Companion artifact | `src/main/resources/db/migration/V1__payflow_schema.sql` (Flyway) |

This document is the engineering design for every requirement FR-1 to FR-7 of the PRD. It binds the implementation to specific classes, data layouts, ordering rules and failure behaviors. Section 9 is a full traceability matrix.

---

## 1. Scope, Stack and Architecture Principles

### 1.1 Scope

In scope: multi-tenant onboarding and API-key lifecycle (FR-1), the double-entry wallet and ledger engine (FR-2), the PaymentIntent state machine with split routing (FR-3), idempotency and concurrency protection (FR-4), the outbox-driven webhook engine (FR-5), the nightly reconciliation engine (FR-6), and the backend support for the React dashboard (FR-7 API surface). Out of scope for this document: the React implementation details themselves (the dashboard consumes the API contract in section 5), and everything listed in PRD 2.2 (live rails, KYC, disputes, partial captures, notifications, SSO).

### 1.2 Stack (as mandated by PRD 1.1)

- **Runtime:** Java 21 with virtual threads enabled (`spring.threads.virtual.enabled=true`); no `synchronized` around blocking I/O (PRD 7.2).
- **Framework:** Spring Boot 3.x — Web, Security (method security), Data JPA (Hibernate `ddl-auto=validate`), Batch, Validation, Actuator.
- **Data:** PostgreSQL 16 (Flyway-owned schema), Redis 7 via Redisson (locks, idempotency records, rate-limit buckets, auth cache), Apache Kafka (single broker, KRaft).
- **Libraries:** Bucket4j (Redis-backed buckets), JJWT/Nimbus (RS256), spring-kafka, ArchUnit, Testcontainers, JaCoCo.
- **Frontend (served separately):** React 19 + TypeScript + TanStack Query + Tailwind + Shadcn UI + Recharts (FR-7).

### 1.3 Architectural principles

1. **One posting path.** `LedgerPostingService` is the only component that inserts `ledger_entries` or mutates `cached_balance`; an ArchUnit test fails the build otherwise (FR-2.2).
2. **Atomic transitions.** State change + ledger rows + balance updates + `OutboxEvent` insert commit in one `@Transactional` unit with a 5-second timeout; no Kafka or HTTP call inside (FR-3.9, FR-4.8).
3. **Fail closed on dependencies.** If Redis is unreachable, mutating financial endpoints return `503 DEPENDENCY_UNAVAILABLE` (FR-4.10); the API keeps working when Kafka is down (FR-5.10).
4. **Integers only.** Money is `BIGINT` minor units end to end; ArchUnit forbids `float`/`double`/`Float`/`Double` in money-handling packages (PRD 7.1).
5. **Tenant isolation at the repository.** Every tenant-owned query filters by `organization_id`; foreign resources surface as `404`, never `403` (FR-1.10, PRD 3.2).

### 1.4 System context

```mermaid
flowchart LR
    subgraph clients["Clients"]
        M["Merchant backend (API keys pk_test_ / sk_test_)"]
        D["React dashboard (JWT users: MA / FM / DEV / PA)"]
        H["Merchant webhook receiver (https)"]
    end
    subgraph payflow["PayFlow API (Spring Boot, Java 21)"]
        GW["REST API v1<br/>security + rate limit + idempotency"]
        PAY["Payment state machine"]
        LED["LedgerPostingService"]
        IDEM["Idempotency + wallet lock manager"]
        OUT["Outbox relay"]
        WHD["Webhook delivery worker"]
        REC["Reconciliation batch job"]
        BOOT["Platform bootstrap"]
    end
    subgraph infra["Infrastructure"]
        PG[("PostgreSQL 16")]
        RD[("Redis 7")]
        KF[["Kafka (KRaft, 1 broker)"]]
    end
    M --> GW
    D --> GW
    GW --> IDEM --> LED --> PG
    GW --> PAY --> LED
    PAY --> OUT
    IDEM --> RD
    OUT --> KF --> WHD --> H
    WHD --> PG
    REC --> PG
    BOOT --> PG
    GW --> PG
```

---

## 2. Runtime Topology and Deployment

### 2.1 Docker Compose reference setup (PRD 7.7)

Single-host compose, 4 vCPU / 8 GB RAM target:

| Service | Image | Notes |
|---|---|---|
| `postgres` | `postgres:16` | One instance; schema owned by Flyway; app role `payflow_app` restricted on `ledger_entries` |
| `redis` | `redis:7` | Redisson client; buckets, locks, idempotency, auth cache |
| `kafka` | `apache/kafka` (KRaft) | Single broker; topics: `payflow.outbox.events`, `payflow.webhooks.deliver`, `payflow.webhooks.retry.1m/.5m/.30m/.2h`, `payflow.webhooks.dlq`, `payflow.webhooks.replay` |
| `app` | PayFlow jar | Spring Boot; virtual threads; Prometheus `/actuator/prometheus` |
| `prometheus`, `grafana` | observation profile | 6-panel dashboard + 4 alert rules provisioned (PRD 7.5) |

### 2.2 Process-internal layout

```
com.payflow
├── common        (errors, ProblemDetail advice, correlation filter, money types, chaos guard)
├── security      (JWT, API-key auth, RBAC, rate limiting)
├── tenancy       (organizations, users, sub-vendors, auth, api keys)      → FR-1
├── ledger        (LedgerPostingService, wallets, ledger views, withdrawals) → FR-2
├── payment       (PaymentIntent state machine, split rules, capture/settle/refund) → FR-3
├── idempotency   (Redis records, fingerprint, interceptor)                 → FR-4
├── outbox        (OutboxEvent, relay, webhook delivery, retries, DLQ, replay) → FR-5
└── reconciliation (Spring Batch job, reporting)                            → FR-6
```

---

## 3. Data Model

### 3.1 Entity-relationship diagram

```mermaid
erDiagram
    ORGANIZATION ||--o{ USER : "employs"
    ORGANIZATION ||--o{ WALLET : "owns"
    ORGANIZATION ||--o{ API_KEY : "issues"
    ORGANIZATION ||--o{ PAYMENT_INTENT : "creates"
    ORGANIZATION ||--o{ SPLIT_RULE : "rules (set per currency)"
    ORGANIZATION ||--o{ WEBHOOK_ENDPOINT : "registers"
    ORGANIZATION ||--o{ OUTBOX_EVENT : "emits"
    ORGANIZATION ||--o{ WEBHOOK_DELIVERY_LOG : "receives"
    ORGANIZATION ||--o{ ORGANIZATION : "parent_of (sub-vendors)"
    USER ||--o{ REFRESH_TOKEN : "owns hashed family"
    WALLET ||--o{ LEDGER_ENTRY : "wallet_id"
    PAYMENT_INTENT ||--o{ LEDGER_ENTRY : "payment_intent_id"
    SPLIT_RULE ||..o{ PAYMENT_INTENT : "snapshot ids in JSONB"
    WEBHOOK_ENDPOINT ||--o{ WEBHOOK_DELIVERY_LOG : "endpoint_id"
    OUTBOX_EVENT ||..o{ WEBHOOK_DELIVERY_LOG : "event_id"

    ORGANIZATION {
        uuid id PK
        varchar name
        uuid parent_organization_id FK "null for platform and merchants"
        timestamptz created_at
    }
    USER {
        uuid id PK
        uuid organization_id FK
        varchar email UK "unique system-wide"
        varchar password_hash "BCrypt cost 12"
        varchar role "4 fixed values"
    }
    REFRESH_TOKEN {
        uuid id PK
        uuid user_id FK
        uuid family_id
        varchar token_hash UK "SHA-256 hex"
        varchar status "ACTIVE | USED | REVOKED"
        timestamptz expires_at "7 days"
    }
    API_KEY {
        uuid id PK
        uuid organization_id FK
        varchar type "PUBLISHABLE | SECRET"
        varchar key_hash UK "SHA-256 hex"
        varchar key_prefix "first 12 chars"
        varchar last4
        varchar status "ACTIVE | REVOKED | EXPIRED"
        timestamptz expires_at
        timestamptz last_used_at
    }
    WALLET {
        uuid id PK
        uuid organization_id FK
        varchar type "ESCROW | AVAILABLE | PLATFORM_FEE"
        char currency "INR | USD"
        bigint cached_balance "CHECK >= 0"
        bigint version "@Version"
    }
    SPLIT_RULE {
        uuid id PK
        uuid organization_id FK
        char currency
        varchar destination_type "PLATFORM_FEE | ESCROW | AVAILABLE"
        uuid destination_wallet_id FK "null for PLATFORM_FEE"
        uuid sub_vendor_organization_id FK "AVAILABLE rules only"
        varchar rule_type "PERCENTAGE | FIXED"
        int bps "1..10000 when PERCENTAGE"
        bigint fixed_amount ">= 1 when FIXED"
        boolean active
        int ordinal
    }
    PAYMENT_INTENT {
        uuid id PK
        uuid organization_id FK
        bigint amount "1..10_000_000_000"
        char currency
        varchar state "6 values"
        varchar merchant_reference "max 64"
        jsonb split_snapshot "immutable copy of active rules"
        uuid capture_transaction_id "set by capture"
        bigint escrow_amount "set by capture"
        varchar idempotency_key
        varchar operation "always CREATE"
    }
    LEDGER_ENTRY {
        uuid id PK
        uuid transaction_id "groups one balanced posting"
        uuid organization_id FK "owning org of the leg"
        varchar direction "DEBIT | CREDIT"
        bigint amount "> 0"
        char currency
        uuid wallet_id FK "null on external legs"
        varchar external_ref "EXTERNAL_PAYER | EXTERNAL_PAYOUT"
        uuid payment_intent_id
        uuid reverses_transaction_id "refund only"
        varchar idempotency_key "financial postings"
        varchar operation "CAPTURE | SETTLE | REFUND | WITHDRAWAL"
        timestamptz created_at
    }
    OUTBOX_EVENT {
        uuid id PK
        uuid aggregate_id "payment intent or wallet"
        varchar event_type "7 catalog values"
        jsonb payload
        varchar correlation_id
        varchar status "PENDING | PUBLISHED"
        timestamptz created_at
    }
    WEBHOOK_ENDPOINT {
        uuid id PK
        uuid organization_id FK
        varchar url "https (http localhost in dev)"
        text event_types "list or star"
        varchar status
        bytea secret_encrypted "AES-256-GCM"
        varchar chaos_mode "NONE | FAIL_500"
    }
    WEBHOOK_DELIVERY_LOG {
        uuid id PK
        uuid event_id
        uuid endpoint_id FK
        uuid organization_id FK
        int attempt_number
        varchar status "SUCCEEDED | RETRY_SCHEDULED | DEAD_LETTERED"
        int http_status "null on timeout"
        varchar error "6 values"
        int duration_ms
        timestamptz next_attempt_at
        uuid replayed_from_id FK
    }
    RECONCILIATION_FINDINGS {
        uuid id PK
        uuid run_id "Spring Batch execution id"
        varchar finding_type "3 values"
        uuid wallet_id
        uuid transaction_id
        bigint expected
        bigint actual
        bigint delta
    }
```

Notes per the verification report (Observations 1–4): the split snapshot lives in `payment_intents.split_snapshot` as a JSONB copy of the active rule rows plus their ids (no new entity); refresh tokens are rows owned by `User`; `reconciliation_findings` is the declared batch infrastructure table; run summaries come from Spring Batch's `JOB_EXECUTION` metadata, not a domain table.

### 3.2 Ledger entry design decisions

- **`organization_id` on every entry.** For wallet legs it is the wallet's owning organization; for `wallet_id IS NULL` external legs it is the acting organization (the intent's organization, or the withdrawing wallet's owner for payouts). This keeps FR-1.10's "every tenant-owned table carries `organization_id`" literal while ledger views still filter through `wallet_id`.
- **Idempotency backstop (FR-4.5).** Each financial posting stamps `idempotency_key` + `operation` on all its rows. Two *partial* unique indexes enforce the `(organization_id, idempotency_key, operation)` tuple on the single external leg of each transaction: one on `external_ref = 'EXTERNAL_PAYER'` (capture, refund) and one on `external_ref = 'EXTERNAL_PAYOUT'` (withdrawal). Settlement posts no external leg, but is structurally one-shot because `CAPTURED → SETTLED` is a state-machine-guarded transition and its legs are internal transfers; a Redis-loss replay therefore degrades to `409 INVALID_STATE_TRANSITION` and moves no money. `payment_intents` carries a plain unique index `(organization_id, idempotency_key, operation)` for creation.
- **Immutability and zero-sum in the database.** `BEFORE UPDATE OR DELETE` trigger raises an exception for any role (FR-2.3). A deferred `CONSTRAINT TRIGGER ... INITIALLY DEFERRED` runs per inserted row at commit and re-checks `SUM(CREDIT) − SUM(DEBIT) = 0` for the whole `transaction_id` group (FR-2.4). The application role gets only `INSERT` + `SELECT` on `ledger_entries`.
- **Indexes.** `(transaction_id)`, `(wallet_id, created_at DESC)` for the ledger viewer, `(organization_id, payment_intent_id)` for intent detail, partial `(status, created_at)` on `outbox_events WHERE status = 'PENDING'` for the relay, `(event_id)` and `(endpoint_id, created_at DESC)` on delivery logs.

---

## 4. Module Designs

### 4.1 Tenancy, Onboarding & API Keys (FR-1)

**Onboarding (`POST /v1/organizations`).** One `@Transactional` service method creates, in order: `Organization` → owner `User` (BCrypt cost 12; unique e-mail enforced by constraint, mapped to `409 EMAIL_ALREADY_REGISTERED`) → four `Wallet` rows (`ESCROW`/`AVAILABLE` × `INR`/`USD`, balance 0) → default `SplitRule` set per currency (`PLATFORM_FEE` 200 bps + `ESCROW` 9800 bps, `ACTIVE`). Any failure rolls back everything — "zero rows behind" is guaranteed by the single transaction. Returns `201`.

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant O as OnboardingService
    participant DB as PostgreSQL
    C->>O: POST /v1/organizations name, ownerEmail, password
    O->>O: validate password >= 12 chars
    O->>DB: BEGIN
    O->>DB: INSERT organization
    O->>DB: INSERT user (BCrypt 12) — unique email
    O->>DB: INSERT wallets ESCROW/AVAILABLE x INR/USD
    O->>DB: INSERT split rules 200 + 9800 bps per currency
    O->>DB: COMMIT
    O-->>C: 201 organization + owner user (no tokens)
    Note over O,DB: any step fails -> ROLLBACK, zero rows
```

**Platform seeding (FR-1.2).** `PlatformBootstrap` (an `ApplicationRunner`) runs after Flyway and is idempotent: if the platform organization does not exist, it creates the platform `Organization`, the two `PLATFORM_FEE` wallets, and the `PLATFORM_ADMIN` user from explicitly configured `PAYFLOW_BOOTSTRAP_ADMIN_EMAIL` / `PAYFLOW_BOOTSTRAP_ADMIN_PASSWORD`. Startup fails before seeding if either value is missing; there are no default credentials. No API creates a `PLATFORM_ADMIN`.

**Users, sub-vendors.** `POST /v1/organizations/{id}/users` (MERCHANT_ADMIN only) creates `MERCHANT_ADMIN` / `FINANCE_MANAGER` / `DEVELOPER` users. `POST /v1/organizations/{id}/sub-vendors` wraps the FR-1.1 transaction for a child organization (`parent_organization_id` set). Vendor funds flow only through the parent's split rules — there is no other credit path to a vendor wallet (FR-3.5).

**Authentication and refresh rotation (FR-1.5).**

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as AuthService
    participant R as Redis/DB
    C->>A: POST /v1/auth/login email, password
    A->>A: BCrypt verify (cost 12)
    A->>R: store refresh hash (SHA-256), family_id, ACTIVE, 7d
    A-->>C: RS256 access JWT 15 min (sub, org, role, kid) + refresh token
    C->>A: POST /v1/auth/refresh presentedToken
    A->>R: lookup hash
    alt status ACTIVE and not expired
        A->>R: mark USED, insert new ACTIVE token (same family)
        A-->>C: new access JWT + new refresh token
    else status USED or REVOKED
        A->>R: revoke whole family
        A-->>C: 401 REFRESH_TOKEN_REUSED
    end
```

The access JWT is RS256 with a `kid` header, keys from the environment (`PAYFLOW_JWT_PRIVATE_KEY` / `_PUBLIC_KEY`), 15-minute TTL, claims `sub` (user id), `org` (organization id), `role`. Both keys are required outside explicitly active `dev`/`test` profiles; a missing active profile is not treated as development. Refresh tokens are 256-bit `SecureRandom` values in Base64url; the server stores only their SHA-256 hashes with `family_id`, `status`, `expires_at`. `POST /v1/auth/logout` revokes the family.

**API keys (FR-1.6–1.9).** Generation: `type` maps to prefix `pk_test_` / `sk_test_`, plus 32 Base62 chars from `SecureRandom`. The full key is returned exactly once; the row stores `key_hash` (SHA-256 hex), `key_prefix` (first 12 chars), `last4`, `status`, `expires_at`, `last_used_at`. Plaintext keys never reach logs or later responses (a log-scrubbing test greps for `sk_test_`).

- **Authentication:** `Authorization: Bearer <key>` → hash → lookup (Redis cache `authkey:{hash}` first, DB second). The resulting `ApiKeyAuthentication` carries org + type + scope.
- **Scope (FR-1.7):** `pk_test_` → create/authorize/read `PaymentIntent`; `sk_test_` → additionally capture/settle/refund; withdrawals, split rules, key management, webhook management require a user JWT. Out-of-scope → `403 FORBIDDEN`.
- **Rotation (FR-1.8):** new key of the same type; old key `expires_at = now + 24 h`; a scheduled sweeper flips expired rows to `EXPIRED`.
- **Revocation (FR-1.9):** `DELETE /v1/api-keys/{id}` sets `REVOKED` and evicts `authkey:{hash}` in the same call, so the next request gets `401 UNAUTHENTICATED` within 1 second. `last_used_at` is updated asynchronously at most once per minute per key (Redis throttle key `lastused:{keyId}` with 60 s TTL, flushed by a scheduled job).

**Tenant isolation (FR-1.10).** All tenant-owned entities carry `organization_id`; repositories extend a `TenantRepository` base whose finders take the caller's org from the `SecurityContext`; lookups return empty rather than forbidden, and controllers translate to `404 NOT_FOUND`. An integration test creates two organizations and asserts every cross-read of `PaymentIntent`, `Wallet`, `ApiKey`, `WebhookEndpoint` returns `404`.

### 4.2 Double-Entry Wallet & Ledger Engine (FR-2)

**The single posting path.** `LedgerPostingService.post(PostingRequest)` validates and writes. The request carries `transactionId` (UUID), `operation`, `idempotencyKey`, `paymentIntentId`, `reversesTransactionId`, and legs `(walletId | null, externalRef | null, DEBIT|CREDIT, amount, currency)`. Validation, in order: at least 2 legs → every `amount > 0` → single currency across legs → each wallet's currency equals the leg currency → `ΣCREDIT − ΣDEBIT = 0`. Any violation throws a typed exception that rolls back the caller's transaction. The same transaction then:

1. inserts all `ledger_entries` rows (with `organization_id` per leg as defined in 3.2),
2. updates each touched wallet's `cached_balance` by its signed delta via JPA `@Version` optimistic check (FR-2.5) — balance change and entries commit atomically,
3. the deferred zero-sum trigger re-verifies at commit (FR-2.4).

An ArchUnit rule (`LedgerArchitectureTest`) fails the build if any class other than `LedgerPostingService` (a) calls `LedgerEntryRepository.save*`, or (b) writes `Wallet.cachedBalance`. A second rule forbids `float`, `double`, `Float`, `Double` in `ledger.*`, `payment.*`, `idempotency.*`, `reconciliation.*`.

**Withdrawal (FR-2.7).** Requires a user JWT (MA/FM per matrix) and `Idempotency-Key`. Order of checks: wallet exists in caller org (else 404) → `type == AVAILABLE` and currency match (else `422 CURRENCY_MISMATCH`) → wallet locks acquired (FR-4.6) → transaction opens → balance check (`422 INSUFFICIENT_BALANCE`, nothing written) → `LedgerPostingService.post` with legs `DEBIT wallet / CREDIT EXTERNAL_PAYOUT` → `OutboxEvent wallet.withdrawal.completed` → commit → release locks. The DB `CHECK (cached_balance >= 0)` is the final guard and must never fire (E4); the service check plus serialized locking prevent it.

**Ledger reads (FR-2.6).** `GET /v1/wallets` lists org wallets with `cached_balance` (denied to DEVELOPER by matrix). `GET /v1/wallets/{id}/ledger` uses keyset pagination over `(created_at, id)` with an opaque base64 cursor; `limit` defaults to 50, caps at 200; filters: `from`, `to`, `payment_intent_id`. Each row exposes `transaction_id`, `direction`, `amount`, `currency`, `payment_intent_id`, `reverses_transaction_id`, `created_at`.

### 4.3 PaymentIntent State Machine & Split Routing (FR-3)

```mermaid
stateDiagram-v2
    [*] --> CREATED : POST /v1/payment-intents (201)
    CREATED --> AUTHORIZED : authorize pm_test_approve
    CREATED --> FAILED : authorize pm_test_decline (402)
    AUTHORIZED --> CAPTURED : capture (ledger posting)
    CAPTURED --> SETTLED : settle (escrow release)
    CAPTURED --> REFUNDED : refund (reverse from ESCROW)
    SETTLED --> REFUNDED : refund (reverse from AVAILABLE)
    REFUNDED --> [*]
    FAILED --> [*]
    note right of AUTHORIZED
        any other action from any state
        returns 409 INVALID_STATE_TRANSITION
        with zero ledger rows
    end note
```

**Split rule set (FR-3.3).** `PUT /v1/split-rules` (body: `currency` + ordered rules) validates the six rules in a single pass and returns `422 SPLIT_RULES_INVALID` with the failed rule number, leaving the current set untouched on any failure. On success: `UPDATE ... SET active = false` for the current set of that currency, insert the new rows `ACTIVE`, one transaction. Rows are immutable after insert (no update path exists in code; enforced by ArchUnit test). PLATFORM_ADMIN may call this for any organization (PRD 3.2 rule 2).

**Creation and snapshot (FR-3.1).** The intent stores `split_snapshot` JSONB — a deep copy of the active rules for the intent currency (destination type, wallet id, sub-vendor org id, rule type, bps/fixed amount, ordinal). Validation before insert: all `FIXED` totals strictly below `amount`, else `422 SPLIT_FIXED_EXCEEDS_AMOUNT` with nothing created. Emits `payment_intent.created` in the same transaction.

**Split calculation (FR-3.4).** Pure integer function `SplitCalculator.compute(amount, snapshot)`:

1. `R = amount − Σ FIXED legs`;
2. each non-escrow percentage leg = `floor(R × bps / 10000)`;
3. escrow leg = `R − Σ non-escrow legs` (all rounding dust lands in escrow; proven ≥ 1 for valid sets in the verification report);
4. zero-amount legs are dropped.

**Capture (FR-3.5).** Guard `AUTHORIZED` (else `409 INVALID_STATE_TRANSITION`, zero rows). In one transaction: `LedgerPostingService.post` with `DEBIT EXTERNAL_PAYER amount` + one `CREDIT` per computed leg (`PLATFORM_FEE` wallet of the platform org in that currency, merchant `ESCROW`, each vendor's `AVAILABLE`); store `capture_transaction_id` and `escrow_amount` on the intent; set state `CAPTURED`; insert `OutboxEvent payment_intent.captured`.

```mermaid
sequenceDiagram
    autonumber
    participant C as Client (sk_test_)
    participant I as IdempotencyFilter
    participant P as PaymentService
    participant L as LedgerPostingService
    participant DB as PostgreSQL
    participant K as Outbox relay
    C->>I: POST /v1/payment-intents/id/capture (Idempotency-Key)
    I->>I: fingerprint ok, not replayed, mark IN_PROGRESS (30 s TTL)
    I->>P: invoke
    P->>P: guard state == AUTHORIZED else 409
    P->>L: post(txn: DEBIT EXTERNAL_PAYER 100000, CREDIT fee 2000, vendor 10000, escrow 88000)
    L->>DB: INSERT ledger_entries (4 rows)
    L->>DB: UPDATE wallets cached_balance (optimistic @Version)
    P->>DB: UPDATE intent state CAPTURED, capture_transaction_id, escrow_amount
    P->>DB: INSERT outbox_events payment_intent.captured
    DB-->>DB: COMMIT (deferred zero-sum trigger re-checks)
    P-->>C: 200 CAPTURED
    I->>I: cache COMPLETED response (24 h)
    K->>K: relay publishes to Kafka, marks PUBLISHED
```

**Settlement (FR-3.6).** Guard `CAPTURED`. Posts `DEBIT merchant ESCROW / CREDIT merchant AVAILABLE` for the stored `escrow_amount` (read back from the capture transaction's escrow leg for audit safety). API/dashboard-triggered only — no scheduler (explicit PRD statement). Emits `payment_intent.settled`.

**Refund (FR-3.7).** Allowed from `CAPTURED` and `SETTLED`, full amount only. The reversal plan derives from the capture transaction rows: every original credit leg is reversed with a `DEBIT` from the wallet that holds the money now — merchant share from `ESCROW` if `CAPTURED`, from `AVAILABLE` if `SETTLED`; fee and vendor legs always from their original wallets — plus `CREDIT EXTERNAL_PAYER amount`, with `reverses_transaction_id = capture_transaction_id`. Pre-flight balance check across all debit wallets: any shortfall → `422 INSUFFICIENT_BALANCE` listing the short wallet ids, zero rows, state unchanged, no event (E11). Success sets `REFUNDED` and emits `payment_intent.refunded`; original rows stay untouched (immutability trigger also guarantees this).

**Reads (FR-3.8).** Detail returns the intent, `split_snapshot`, and state history assembled from `outbox_events WHERE aggregate_id = intent` (`event_type` → state, `created_at`) plus `ledger_entries WHERE payment_intent_id = intent` grouped by `transaction_id`. List supports state filter and keyset pagination.

### 4.4 Idempotency & Concurrency Protection (FR-4)

**Interceptor chain order per request:** rate limiter (7.3) → authentication (JWT or API key) → idempotency interceptor (mutating financial endpoints) → wallet lock manager → `@Transactional` service.

```mermaid
flowchart TD
    A["Request with Idempotency-Key"] --> B{"Key matches<br/>16-64 of A-Za-z0-9_-"}
    B -- no --> E1["400 IDEMPOTENCY_KEY_REQUIRED"]
    B -- yes --> C["fingerprint = SHA-256<br/>method + path + canonical body"]
    C --> D{"Redis GET idem:org:key"}
    D -- miss --> E["SET idem:org:key = IN_PROGRESS<br/>TTL 30 s (NX)"]
    E -- acquired --> F["run handler in<br/>wallet-locked transaction"]
    E -- lost race --> G["409 IDEMPOTENCY_IN_PROGRESS<br/>Retry-After 1"]
    F --> H{"status class"}
    H -- 2xx / 402 / 409 STATE / 422 --> I["cache COMPLETED response<br/>TTL 24 h"]
    H -- 429 / 5xx / WALLET_BUSY / CONCURRENT_MODIFICATION --> J["DEL record<br/>client retries same key"]
    D -- hit --> K{"fingerprint equal?"}
    K -- no --> L["422 IDEMPOTENCY_KEY_REUSED"]
    K -- yes --> M{"record status"}
    M -- COMPLETED --> N["replay cached bytes<br/>Idempotent-Replayed: true"]
    M -- IN_PROGRESS --> G
    I --> N2["respond"]
```

- **Canonical body:** JSON parsed and re-serialized with recursively sorted keys, no whitespace, numbers preserved as integers — so byte-different but semantically identical bodies still match, while any value change mismatches (E2).
- **Database backstop (FR-4.5):** as designed in 3.2 — partial unique indexes on external legs plus the creation uniqueness. If Redis loses a `COMPLETED` record, the replay reaches the transaction, hits the constraint, and the service reconstructs the original response from stored rows (intent + entries by `(org, key, operation)`), returning it with `Idempotent-Replayed: true`; a distinct transaction row can never be created twice.
- **Wallet locks (FR-4.6):** Redisson `RLock` at `lock:wallet:{id}`, acquired for **every** wallet the operation touches in ascending `wallet_id` order (deadlock-free), before the DB transaction opens; wait 2 s, lease 10 s; release in `TransactionSynchronization.afterCompletion` (commit and rollback). Acquisition failure → `409 WALLET_BUSY`, `Retry-After: 1`, nothing started.
- **Optimistic locking (FR-4.7):** `Wallet.version` `@Version`; on `OptimisticLockingFailureException` the whole posting transaction retries up to 3 times with 25/50/100 ms delays ± 20 % jitter, then `409 CONCURRENT_MODIFICATION` (record deleted so the key is retryable).
- **Transaction timeout (FR-4.8):** `@Transactional(timeout = 5)` on every financial transition — below the 10 s lease, so a lock cannot expire while its transaction is open.
- **Serialization proof (FR-4.9/E4/K4):** two concurrent withdrawals of 800 on a 1,000 balance: lock serializes; the second transaction reads the committed 200 and returns `422 INSUFFICIENT_BALANCE`; the `CHECK` never fires. Covered by a Testcontainers test with a 1,000-thread barrier variant for K4.
- **Redis outage (FR-4.10):** the interceptor fails closed with `503 DEPENDENCY_UNAVAILABLE` and `Retry-After: 5` for mutating financial endpoints; no idempotency check, no lock, no transaction — zero ledger writes (E15). Read endpoints fall back to in-memory Bucket4j (PRD 7.3).

### 4.5 Outbox-Driven Webhook Engine (FR-5)

**Pipeline.**

```mermaid
flowchart TD
    T["Domain transaction commits:<br/>state change + ledger + outbox row PENDING"] --> R["Relay poller every 500 ms<br/>SELECT ... FOR UPDATE SKIP LOCKED<br/>LIMIT 100 ORDER BY created_at"]
    R --> K["publish to payflow.outbox.events<br/>key = aggregate_id"]
    K --> M["mark PUBLISHED<br/>(crash between publish and mark = duplicate,<br/>consumers dedupe on event_id)"]
    K --> W["Delivery worker (virtual threads)"]
    W --> S{"resolve subscribed endpoints<br/>event_types match or star"}
    S --> G{"SSRF guard: resolve URL<br/>private/loopback outside dev?"}
    G -- blocked --> LG["log HTTP_4XX-style CONNECTION_ERROR,<br/>retry chain continues"]
    G -- allowed --> SIG["HMAC-SHA256 secret over 't.rawbody'<br/>X-PayFlow-Signature: t=...,v1=...<br/>X-Correlation-ID"]
    SIG --> H2["POST, 5 s timeout, no redirect follow"]
    H2 -- 2xx --> OK["log SUCCEEDED"]
    H2 -- fail --> RT["log RETRY_SCHEDULED + error,<br/>publish to retry.1m"]
    RT --> R1["retry.1m -> retry.5m -> retry.30m -> retry.2h"]
    R1 -- 5th failure --> DLQ["payflow.webhooks.dlq,<br/>log DEAD_LETTERED"]
    DLQ -. manual replay (FR-5.9) .-> RP["replay topic -> fresh chain,<br/>replayed_from_id set"]
```

- **Outbox write (FR-5.3):** every domain transition inserts `OutboxEvent(id, aggregate_id, event_type, payload JSONB, correlation_id, status PENDING, created_at)` inside the caller's transaction; `payment_intent_id` joins give FR-3.8's history.
- **Relay (FR-5.4):** 500 ms poll, `FOR UPDATE SKIP LOCKED`, batches of 100, Kafka `aggregate_id` partition key (first attempts for one intent keep order — FR-5.11), `PUBLISHED` only after broker ack; crash between publish and mark is an at-least-once duplicate, deduplicated by consumers on `event_id` (E9). Broker outage: API unaffected, rows stay `PENDING`, relay backs off 1 s doubling to a 30 s cap, resumes in `created_at` order (E8), `outbox_relay` health indicator reports `DOWN` while failing.
- **Delivery worker (FR-5.5):** spring-kafka listener on `payflow.outbox.events`; per event, endpoint resolution and HTTP send run on virtual threads outside any DB transaction. Success = any 2xx within 5 s. Non-2xx, timeout, connection error, or a 3xx (never followed) = failure. After every attempt one `WebhookDeliveryLog` row commits; failures publish to the next retry topic; the Kafka offset commits only after both (no lost or double-counted attempts beyond at-least-once replays, which the attempt writer tolerates by recomputing `attempt_number` from prior logs).
- **Signature (FR-5.6):** `X-PayFlow-Signature: t=<unix seconds>,v1=<64 hex>` where `v1 = HMAC-SHA256(secret, "<t>.<raw body>")` over the exact bytes sent; `X-Correlation-ID` and `Content-Type: application/json` always present. Receivers compare constant-time and reject age > 300 s (reference verifier in `docs/webhook-verification.md`).
- **Retry schedule (FR-5.7):** waits 1 m, 5 m, 30 m, 2 h → cumulative T+0, T+1m, T+6m, T+36m, T+156m; attempt 5 failure → `payflow.webhooks.dlq` + `DEAD_LETTERED`; never a sixth attempt. Retry-topic consumers hold records until due (per-topic in-memory delay queue; at-least-once redelivery is harmless because attempt numbers derive from committed logs) — K7 asserts each retry within ± 10 s of schedule.
- **Endpoint configuration (FR-5.1):** max 5 per org (service-enforced); `https` required (http on `localhost` only under explicit `dev`/`test` profiles); SSRF guard rejects non-public IPv4/IPv6 ranges (including CGNAT and ULA) at delivery time and pins the HTTP client's DNS results to those validated addresses; secret `whsec_` + 32 random bytes Base64url shown once, stored AES-256-GCM (`PAYFLOW_ENCRYPTION_KEY`), required outside explicit `dev`/`test` profiles because HMAC needs plaintext at send time.
- **Delivery log (FR-5.8):** `event_id`, `endpoint_id`, `attempt_number`, `status SUCCEEDED | RETRY_SCHEDULED | DEAD_LETTERED`, `http_status` (null on timeout), `error TIMEOUT | CONNECTION_ERROR | HTTP_5XX | HTTP_4XX | REDIRECT | SIMULATED_500`, `duration_ms`, `next_attempt_at`, `replayed_from_id`.
- **Chaos (FR-5.1/7.7/7.8):** when `payflow.chaos.enabled=true`, the worker honors `chaos_mode=FAIL_500` by recording `SIMULATED_500` without an HTTP call, and divides all retry waits by 60 (1 s, 5 s, 30 s, 120 s ≈ 156 s end to end). When chaos is disabled, chaos headers and toggles return `403 CHAOS_DISABLED` and the dashboard toolbar does not render.
- **Manual replay (FR-5.9):** `POST /v1/webhook-deliveries/{id}/replay` (MA/DEV): publishes to `payflow.webhooks.replay` targeting the original endpoint, starting a fresh chain at attempt 1 within 5 s with identical payload, fresh signature timestamp, and `replayed_from_id` on the new rows. No `Idempotency-Key` — it moves no money; receivers dedupe on event id.

### 4.6 Nightly Reconciliation Engine (FR-6)

```mermaid
flowchart LR
    S["Spring Batch job, cron 0 0 2 * * * Asia/Kolkata<br/>payflow.reconciliation.cron"] --> RD["Reader: wallets, chunk 1000"]
    RD --> PR["Processor per wallet, REPEATABLE READ read-only snapshot:<br/>cached_balance vs SUM CREDIT - SUM DEBIT"]
    PR -- mismatch --> F1["BALANCE_MISMATCH expected/actual/delta"]
    PR -- cached_balance < 0 --> F2["NEGATIVE_BALANCE"]
    TX["Transaction scan:<br/>per transaction_id signed sum"] -- "sum != 0" --> F3["UNBALANCED_TRANSACTION"]
    F1 --> WR["Writer: reconciliation_findings rows<br/>(never edits wallet or ledger)"]
    F2 --> WR
    F3 --> WR
    WR --> LS["JobExecution summary:<br/>started_at, finished_at, wallets_checked,<br/>transactions_checked, anomalies_found,<br/>status COMPLETED / COMPLETED_WITH_ANOMALIES / FAILED"]
    LS --> GA["gauge payflow_reconciliation_anomalies,<br/>ERROR log per finding with correlationId,<br/>red banner via latest run status"]
```

- **Scope and isolation.** Wallet comparison reads `cached_balance` and the ledger sum from the same `REPEATABLE READ` read-only snapshot (PRD 7.1). The transaction scan aggregates signed sums per `transaction_id` over the run window in chunks. The job writes only findings — "never edits a wallet or a ledger row" is enforced by code review plus an ArchUnit test that reconciliation classes do not reference `LedgerPostingService` or wallet mutation repositories.
- **Reporting (FR-6.5).** `GET /v1/reconciliation/runs` (paginated summaries from Batch metadata) and `GET /v1/reconciliation/runs/{id}/findings`; organization roles see findings for their own wallets, `PLATFORM_ADMIN` sees all.
- **Performance (FR-6.7).** Chunked aggregation against the `(wallet_id, created_at)` and `(transaction_id)` indexes keeps a 1,000,000-entry run under 5 minutes on the reference setup; a Testcontainers benchmark seeds 1M rows and times the run.
- **Flagging (FR-6.6).** Gauge `payflow_reconciliation_anomalies` set to the run's anomaly count (0 on clean runs), one `ERROR` log per finding carrying the run's correlation id, and the dashboard banner driven by the latest run status (`COMPLETED_WITH_ANOMALIES` = red).

### 4.7 Cross-Cutting Concerns

**RBAC (PRD 3.2).** Spring Security method security maps every matrix cell: `@PreAuthorize` on service methods (e.g., settle → `MERCHANT_ADMIN` or `FINANCE_MANAGER`; replay → `MERCHANT_ADMIN` or `DEVELOPER`; split rules → all but `DEVELOPER`; user creation → `MERCHANT_ADMIN` only). API-key calls authenticate as `ApiKeyAuthentication` whose authority is the FR-1.7 scope, checked before role checks. Denials map to `403 FORBIDDEN` except cross-tenant lookups, which resolve through repositories to `404 NOT_FOUND`. An automated test class iterates the whole matrix — every denied cell has a case (PRD 7.4).

**Rate limiting (PRD 7.3).** Bucket4j buckets in Redis, checked before authentication and idempotency: general 200 capacity / 100 per s keyed by API key id or user id; mutating financial 40 / 20 per s; auth endpoints 10 per minute by client IP. Exceeded → `429 RATE_LIMITED` with `Retry-After`, `X-RateLimit-Limit`, `X-RateLimit-Remaining`; a `429` is never cached as an idempotent result (E18). Redis down → in-memory buckets for reads; financial mutations already fail closed (FR-4.10).

**Correlation (PRD 7.5).** `CorrelationIdFilter` accepts `X-Correlation-ID` matching `^[A-Za-z0-9_-]{8,64}$` or generates a UUIDv4; the value echoes on every response, enters MDC as `correlationId`, and propagates into `OutboxEvent.correlation_id`, Kafka message headers, and outbound webhook requests. JSON logs carry `correlationId`, `organizationId`, `paymentIntentId` when present; a scrubbing test asserts `sk_test_`, `whsec_`, and `Authorization` never appear.

**Observability.** Micrometer meters exactly as listed in PRD 7.5 (`payflow_ledger_imbalance_total` must stay 0, wired to reconciliation findings and the deferred-trigger violation counter). Grafana is provisioned with the six required panels; Prometheus alert rules ship as YAML; `/actuator/health` composes PostgreSQL, Redis, Kafka (via `spring-kafka` health), and the custom `outbox_relay` indicator.

**Error contract (PRD 7.6).** One `@RestControllerAdvice` maps every exception to RFC 7807 `ProblemDetail` (`application/problem+json`) with `type`, `title`, `status`, `detail`, `instance`, plus `code` and `correlationId`. The 20 catalog codes are implemented as an enum `ErrorCode(status, title)` so each code keeps exactly one HTTP status; anything unmapped surfaces as a generic `500` problem with a correlation id rather than inventing a code outside the catalog.

**Money in JSON.** Amounts serialize as JSON integers (`long`); 10^10 < 2^53 keeps JavaScript exact. The frontend's `formatMinorUnits` (FR-7.2) mirrors the backend with quotient/remainder formatting; its unit tests cover `1`, `99`, `100`, `10000000000` for both currencies.

---

## 5. API Contract

All errors use RFC 7807 with the codes of PRD 7.6. All mutating financial endpoints require `Idempotency-Key` (16–64 of `A-Za-z0-9_-`).

| # | Endpoint | Auth (role / key scope) | Idem-Key | Success | Notable errors |
|---|---|---|---|---|---|
| 1 | `POST /v1/organizations` | public | no | 201 org + owner | 400 `VALIDATION_FAILED`, 409 `EMAIL_ALREADY_REGISTERED` |
| 2 | `POST /v1/organizations/{id}/sub-vendors` | MA (parent org) | no | 201 child org | 404, 409 `EMAIL_ALREADY_REGISTERED` |
| 3 | `POST /v1/organizations/{id}/users` | MA | no | 201 user | 403, 409 `EMAIL_ALREADY_REGISTERED` |
| 4 | `POST /v1/auth/login` | public (IP bucket) | no | 200 tokens | 401 `UNAUTHENTICATED`, 429 `RATE_LIMITED` |
| 5 | `POST /v1/auth/refresh` | public (IP bucket) | no | 200 tokens | 401 `REFRESH_TOKEN_REUSED` |
| 6 | `POST /v1/auth/logout` | any JWT | no | 204 | 401 |
| 7 | `POST /v1/api-keys` | MA, DEV (JWT) | no | 201 key (plaintext once) | 403 |
| 8 | `POST /v1/api-keys/{id}/rotate` | MA, DEV | no | 201 new key | 404, 403 |
| 9 | `DELETE /v1/api-keys/{id}` | MA, DEV | no | 204 (cache evicted) | 404, 403 |
| 10 | `PUT /v1/split-rules` | PA, MA, FM | no | 200 new active set | 422 `SPLIT_RULES_INVALID`, `CURRENCY_MISMATCH`, 403 |
| 11 | `GET /v1/split-rules` | PA, MA, FM | no | 200 set | 404, 403 |
| 12 | `POST /v1/payment-intents` | pk / sk key, MA, FM, DEV | **yes** | 201 CREATED | 422 `SPLIT_FIXED_EXCEEDS_AMOUNT`, idem family, 429 |
| 13 | `POST /v1/payment-intents/{id}/authorize` | pk / sk, MA, FM, DEV | **yes** | 200 AUTHORIZED | 400 `VALIDATION_FAILED` (unknown token), 402 `PAYMENT_DECLINED`, 409 `INVALID_STATE_TRANSITION` |
| 14 | `POST /v1/payment-intents/{id}/capture` | sk, MA, FM, DEV | **yes** | 200 CAPTURED | 409 `INVALID_STATE_TRANSITION`, `WALLET_BUSY`, `CONCURRENT_MODIFICATION` |
| 15 | `POST /v1/payment-intents/{id}/settle` | sk, MA, FM | **yes** | 200 SETTLED | 403 (DEV/PA), 409 |
| 16 | `POST /v1/payment-intents/{id}/refund` | sk, MA, FM | **yes** | 200 REFUNDED | 422 `INSUFFICIENT_BALANCE` (+ short wallet ids), 409 |
| 17 | `GET /v1/payment-intents/{id}` | pk / sk, all roles (own org) | no | 200 intent + history + snapshot | 404 |
| 18 | `GET /v1/payment-intents` | pk / sk, all roles | no | 200 page (state filter) | 404 |
| 19 | `GET /v1/wallets` | MA, FM, PA | no | 200 wallets | 403 (DEV) |
| 20 | `GET /v1/wallets/{id}/ledger` | MA, FM, PA | no | 200 page (cursor) | 403, 404 |
| 21 | `POST /v1/wallets/{id}/withdrawals` | MA, FM (JWT) | **yes** | 200 withdrawal | 422 `CURRENCY_MISMATCH` / `INSUFFICIENT_BALANCE`, 409 `WALLET_BUSY` |
| 22 | `POST /v1/webhook-endpoints` | MA, DEV | no | 201 (secret once) | 422 (max 5, bad url) |
| 23 | `POST /v1/webhook-endpoints/{id}/chaos` | MA, DEV | no | 200 mode set | 403 `CHAOS_DISABLED` |
| 24 | `GET /v1/webhook-deliveries` | MA, DEV | no | 200 logs (filters) | 403 |
| 25 | `POST /v1/webhook-deliveries/{id}/replay` | MA, DEV | no | 202 replay started | 404, 403 |
| 26 | `GET /v1/reconciliation/runs` | MA, FM, PA | no | 200 runs | 403 |
| 27 | `GET /v1/reconciliation/runs/{id}/findings` | MA, FM, PA | no | 200 findings | 403, 404 |

Chaos header `X-PayFlow-Chaos-Delay-Ms` on any request while chaos is disabled → `403 CHAOS_DISABLED` (FR-7.8). When enabled, the server commits the work first, then delays the response by the header value (Story 6), and the 2-second client abort followed by a same-key retry replays the cached `201`.

---

## 6. Testing and Verification Strategy (KPI mapping)

| KPI | Test vehicle |
|---|---|
| K1 p99 < 200 ms | Gatling-style load rig against the compose stack (documented script; CI runs a reduced profile) |
| K2 zero imbalance | Post-migration unit checks + reconciliation integration test after 10,000 mixed operations |
| K3 replay accuracy | Testcontainers test: 10,000 duplicate creates per key → 1 row, byte-identical bodies |
| K4 no negative balances | Testcontainers: 1,000 concurrent withdrawals on one wallet |
| K5 zero outbox loss | Kafka broker restart mid-run; compare outbox rows to consumed events |
| K6 signature validity | Contract test with the reference verifier of `docs/webhook-verification.md` |
| K7 retry timing ± 10 s | Chaos-mode run (÷60 schedule) asserting log timestamps |
| K8 reconciliation detection | 20 injected discrepancies → 20 findings, 0 on clean seed |
| K9 ≥ 85 % coverage | JaCoCo gates on `ledger`, `payment`, `idempotency`, `outbox` packages; build fails below target |

Layers: pure unit tests (JUnit 5 + Mockito, no containers) for calculators, validators, and state guards; integration tests use Testcontainers PostgreSQL/Redis/Kafka — no mocks for infrastructure (PRD 7.7); ArchUnit enforces the single posting path, no-float, and reconciliation read-only rules; GitHub Actions runs everything on every PR.

## 7. Configuration Surface

| Variable | Consumer |
|---|---|
| `PAYFLOW_BOOTSTRAP_ADMIN_EMAIL` / `_PASSWORD` | Platform bootstrap (FR-1.2) |
| `PAYFLOW_JWT_PRIVATE_KEY` / `PAYFLOW_JWT_PUBLIC_KEY` | RS256 signing/verification |
| `PAYFLOW_ENCRYPTION_KEY` | AES-256-GCM webhook secret storage |
| `platform.min-fee-bps` (default 100) | Split-rule validation (FR-3.3) |
| `payflow.chaos.enabled` (false in prod) | Chaos guard (FR-7.8) |
| `payflow.reconciliation.cron` (0 0 2 * * * Asia/Kolkata) | Batch job (FR-6.1) |
| `spring.datasource` / Redis / Kafka coordinates | Compose wiring |

## 8. Traceability Matrix

| PRD item | HLD section | Implementation package |
|---|---|---|
| FR-1.1–1.10 | 4.1 | `tenancy` |
| FR-2.1–2.7 | 3.2, 4.2 | `ledger` |
| FR-3.1–3.9 | 4.3 | `payment` |
| FR-4.1–4.10 | 3.2, 4.4 | `idempotency` (+ `security`) |
| FR-5.1–5.11 | 4.5 | `outbox` |
| FR-6.1–6.7 | 4.6 | `reconciliation` |
| FR-7.2/7.3/7.4/7.6 API support | 5 | controllers + `common` |
| PRD 3.2 RBAC | 4.7 | `security` |
| PRD 7.3 rate limits | 4.7 | `security.ratelimit` |
| PRD 7.5 observability | 4.7 | `common.correlation`, `config.metrics` |
| PRD 7.6 error contract | 4.7 | `common.error` |
| Edge cases E1–E20 | 4.3–4.7 + tests | per-module exception paths |

## 9. Assumptions and Open Items

1. **Verified baseline.** The Section 9 sign-off passed in full (`VERIFICATION.md`); its six observations are binding design notes here (3.2, 4.4).
2. **Snapshot over references.** `split_snapshot` JSONB is authoritative for capture/settle/refund legs; rule rows supply audit provenance.
3. **Backstop completeness.** Redis-loss replays of capture/refund/withdrawal/create are constrained by DB uniqueness; settle relies on the one-shot state machine (3.2). This is accepted as satisfying FR-4.5's "no second row" guarantee.
4. **Tooling note.** The delivered backend is compiled and unit-tested in this workspace (Maven + JDK 21); the Testcontainers suite requires a Docker-enabled environment (compose file and CI workflow provided). In-sandbox schema validation runs against a local PostgreSQL 16 via Flyway.
5. **Deferred to implementation review.** Grafana dashboard JSON and the load-rig profile are scaffolded but tuned during performance verification (K1).
