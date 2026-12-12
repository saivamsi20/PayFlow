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
Before starting a fresh database, set `PAYFLOW_BOOTSTRAP_ADMIN_EMAIL` and
`PAYFLOW_BOOTSTRAP_ADMIN_PASSWORD`; also configure both RS256 JWT keys and a
Base64-encoded 32-byte `PAYFLOW_ENCRYPTION_KEY`. Missing profiles are treated
as non-development. Ephemeral JWT keys and the deterministic webhook key are
available only when `SPRING_PROFILES_ACTIVE=dev` or `test` is explicitly set.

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

## Password reset (FR-1.6) — forgot-password walkthrough

1. `/login` → **Forgot password?** → enter email → `POST /v1/auth/forgot-password`
   answers `202 {"status":"accepted"}` whether or not the account exists
   (no user enumeration).
2. The mail carries TWO secrets: a 6-digit OTP (10 min) and a reset link
   `/reset-password?token=…` (30 min). With `payflow.mail.mode=log` (default)
   delivery is skipped without logging the recipient or message; set
   `PAYFLOW_MAIL_MODE=smtp` for real delivery.
3. Open `/reset-password?token=…` from the email and enter the OTP from that
   same message. `verify-reset-otp` requires the link token and code together.
4. Set the new password (min 12 chars) → `reset-password` claims the request
   atomically, rewrites the BCrypt hash and **revokes every refresh token** —
   all sessions are signed out.
5. Guards: 5 OTP verification attempts lock the request; max 3 reset mails per
   user per hour; both secrets required; token stored only as SHA-256.

## Layout

```
com.payflow
├── common         error catalog (7.6), RFC 7807 advice, correlation, chaos, JSON
├── security       JWT (RS256), API-key auth, RBAC, Bucket4j rate limiting
├── tenancy        onboarding, sub-vendors, refresh rotation, API keys, reset (FR-1)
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
- Backend: `mvn test` — **93 tests green** including the 14-test
  `PasswordResetServiceTest` (lockout, expiry, single use, no user
  enumeration, session revocation); see `docs/BLOCKER_FIXES.md` and
  `docs/REQUIREMENTS_COMPLETION.md`.
- E2E smoke: forgot-password → verify OTP → reset → re-login all PASS against
  a live stack (PostgreSQL 16 + Redis 7, `payflow.mail.mode=log`).
- Observability (PRD 7.5): provisioned Grafana dashboard, Prometheus scrape
  and alert rules in `ops/`, wired into docker-compose.
- JaCoCo gates K9 (>= 85% on `ledger`, `payment`, `idempotency`, `outbox`).

## Environment variables

| Variable | Purpose |
|---|---|
| `PAYFLOW_BOOTSTRAP_ADMIN_EMAIL` / `_PASSWORD` | required to seed the platform administrator in a fresh database; there are no default credentials |
| `PAYFLOW_MAIL_MODE` | `log` (default; does not deliver or log message contents) or `smtp` |
| `PAYFLOW_SMTP_HOST` / `_PORT` / `_USERNAME` / `_PASSWORD` | SMTP credentials when mode=smtp |
| `PAYFLOW_FRONTEND_URL` | base URL used in reset links |
| `PAYFLOW_JWT_PRIVATE_KEY` / `PAYFLOW_JWT_PUBLIC_KEY` | RS256 signing keys (PEM); required outside explicit `dev`/`test` profiles |
| `PAYFLOW_ENCRYPTION_KEY` | Base64 32-byte AES-256-GCM key for webhook secrets; required outside explicit `dev`/`test` profiles |
| `PAYFLOW_DB_URL` / `PAYFLOW_DB_USER` / `PAYFLOW_DB_PASSWORD` | PostgreSQL connection |
| `PAYFLOW_REDIS_HOST` / `PAYFLOW_REDIS_PORT` | Redis connection |
| `PAYFLOW_KAFKA_BOOTSTRAP` | Kafka brokers |
| `PAYFLOW_CHAOS_ENABLED` | binds to `payflow.chaos.enabled`; chaos switches (default false in production) |
