# PayFlow — Multi-Tenant Split-Payment Platform (Backend)

Implementation of the PayFlow PRD v1.0 (test mode only: `pk_test_` / `sk_test_`
keys, no live rails). Every money movement is a balanced double-entry
`LedgerEntry` posting; every mutating financial endpoint is idempotent;
domain events flow through a transactional outbox to Kafka and out to
merchants as HMAC-signed webhooks with 1m/5m/30m/2h retries and a DLQ; a
nightly Spring Batch job reconciles every wallet and every transaction.

## Documents

| Document | Purpose |
|---|---|
| [`docs/VERIFICATION.md`](docs/VERIFICATION.md) | Six-point pre-implementation sign-off of PRD Section 9 (all PASS, arithmetic machine-checked) |
| [`docs/HLD.md`](docs/HLD.md) | Full high-level design: architecture, ERD, state machine, sequences, API contract, traceability |
| [`docs/webhook-verification.md`](docs/webhook-verification.md) | Reference verifier for `X-PayFlow-Signature` (FR-5.6) |
| [`src/main/resources/db/migration/V1__payflow_schema.sql`](src/main/resources/db/migration/V1__payflow_schema.sql) | Flyway schema: tables, triggers (immutability + deferred zero-sum), CHECK constraints, FR-4.5 backstop indexes |

## Quick start

```bash
# 1. Build (unit tests; no containers needed)
mvn test

# 2. Full suite: Testcontainers integration tests + JaCoCo K9 gate (needs Docker)
mvn verify

# 3. Run the reference stack (PostgreSQL 16, Redis 7, Kafka KRaft, app)
mvn package -DskipTests && docker compose up -d --build
```

The app starts on `:8080`. `GET /actuator/health` reports PostgreSQL, Redis,
Kafka and `outbox_relay`. Prometheus metrics on `/actuator/prometheus`.

## Money-path walkthrough (matches PRD Stories 1-6)

1. `POST /v1/organizations` — onboards the org, its MERCHANT_ADMIN, four
   wallets (ESCROW/AVAILABLE x INR/USD) and the default 200/9800 bps rule
   set, atomically.
2. `POST /v1/api-keys` — returns a `sk_test_...` key exactly once.
3. `PUT /v1/split-rules` — replaces the rule set (e.g. fee 200, vendor 1000,
   escrow 8800 bps); the previous set stays active if validation fails.
4. `POST /v1/payment-intents` with `Idempotency-Key` — snapshots the rules,
   returns 201 CREATED.
5. `.../authorize` (`pm_test_approve|pm_test_decline`) — `pm_test_decline`
   commits FAILED and answers 402 PAYMENT_DECLINED.
6. `.../capture` — posts the balanced transaction (DEBIT EXTERNAL_PAYER +
   credits into PLATFORM_FEE / vendor AVAILABLE / ESCROW), 100000 ->
   2000/10000/88000.
7. `.../settle` — releases escrow into AVAILABLE.
8. `.../refund` — posts the compensating transaction; the merchant share
   leaves ESCROW before settlement and AVAILABLE after.
9. `POST /v1/wallets/{id}/withdrawals` — locked, idempotent payout from
   AVAILABLE only.

With `payflow.chaos.enabled=true` the dashboard toolbar can send duplicate
creates with one shared key (exactly one PaymentIntent appears), delay
responses past the client abort (`X-PayFlow-Chaos-Delay-Ms: 3000`), and flip
an endpoint to FAIL_500 — retries then run on the divided schedule
(1s/5s/30s/120s, full chain in ~156s) with SIMULATED_500 log rows.

## Layout

```
com.payflow
├── common         error catalog (7.6), RFC 7807 advice, correlation, chaos, JSON
├── security       JWT (RS256), API-key auth, RBAC, Bucket4j rate limiting
├── tenancy        onboarding, sub-vendors, refresh rotation, API keys (FR-1)
├── ledger         LedgerPostingService, wallets, ledger viewer, withdrawals (FR-2)
├── payment        state machine, split rules + calculator, capture/settle/refund (FR-3)
├── idempotency    Redis records, fingerprint, wallet locks, optimistic retries (FR-4)
├── outbox         relay, webhook delivery worker, retry topics, DLQ, replay (FR-5)
└── reconciliation Spring Batch job, findings, reporting (FR-6)
```

## Verification status

- PRD Section 9 sign-off: **all six points PASS** (see `docs/VERIFICATION.md`).
- Schema: executed on PostgreSQL 16; **18/18 invariant checks** (zero-sum at
  commit, immutability incl. TRUNCATE, non-negative balances, wallet
  uniqueness, rule-shape CHECKs, amount ranges, key format, FR-4.5 backstop).
- Backend: `mvn test` — **37/37 unit tests green**, full compile clean.
- Integration suite (`mvn verify`): Testcontainers PostgreSQL/Redis/Kafka
  covering Stories 1-5, E4 concurrency, tenant isolation, reconciliation K8
  and webhook timing — designed for CI (`/.github/workflows/ci.yml`).
- JaCoCo gates K9 (>= 85% on `ledger`, `payment`, `idempotency`, `outbox`).

## Environment variables
 
| Variable | Purpose |
|---|---|
| `PAYFLOW_BOOTSTRAP_ADMIN_EMAIL` / `_PASSWORD` | platform seeding (FR-1.2) |
| `PAYFLOW_JWT_PRIVATE_KEY` / `PAYFLOW_JWT_PUBLIC_KEY` | RS256 signing keys (PEM); empty = ephemeral dev keys |
| `PAYFLOW_ENCRYPTION_KEY` | Base64 32-byte AES-256-GCM key for webhook secrets |
| `PAYFLOW_DB_URL` / `PAYFLOW_DB_USER` / `PAYFLOW_DB_PASSWORD` | PostgreSQL connection |
| `PAYFLOW_REDIS_HOST` / `PAYFLOW_REDIS_PORT` | Redis connection |
| `PAYFLOW_KAFKA_BOOTSTRAP` | Kafka brokers |
| `payflow.chaos.enabled` | chaos switches (default false in production) |
