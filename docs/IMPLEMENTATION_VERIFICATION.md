# PayFlow — Post-Implementation Source Verification Report

| Field | Value |
|---|---|
| Purpose | Verify the implemented PayFlow codebase (115 files) against every requirement in the source documents |
| Sources verified | `PRD.md` v1.0 (2026-11-23, Approved for Engineering) · `LLD.md` (§0 decisions D1–D12) · `V1__init_schema.sql` + `V2__reconciliation_findings.sql` (reference schema) · repo `docs/HLD.md` (592 lines) |
| Note on uploads | The uploaded `HLD.md` is byte-identical to `PRD.md` (same SHA-256/MD5); the operative architecture source is the repo's `docs/HLD.md` |
| Method | Full PRD requirement extraction → three-module deep trace (tenancy/security/idempotency, ledger/payment, outbox/reconciliation/common) → independent re-verification of every critical claim in the code → execution evidence |
| Execution evidence | Unit suite re-run: **37/37 tests pass** (9 classes). `scripts/verify_prd_math.py`: **ALL CHECKS PASSED** (worked examples, 4 money flows, 20,000-case split property test, retry/TTL arithmetic) |
| Environment limit | Testcontainers integration tests were **not** executed (no Docker in the verification sandbox); all wire-level findings below are confirmed by direct code reading, and two of them are startup blockers that would fail every IT's Spring context |
| Reviewer | PayFlow engineering verification, 2026-11-30 |

---

## 0. Resolution status (2026-12-01)

All P0 and P1 defects of this report are fixed and verified; see `docs/BLOCKER_FIXES.md` for root cause, change and evidence per item. Booting the fixed build against a real PostgreSQL 16 also surfaced four start-up/runtime defects not listed below, all fixed: `char(n)` DDL columns (`currency`, `key_hash`, `token_hash`) mapped as `varchar(n)`, `webhook_endpoints.url text` mapped as `varchar(255)`, `organizations.name` nullability, and `String` → `jsonb` inserts rejected by the driver (now bound through `PostgresJsonbJdbcType`).

| # | Item | Status |
|---|---|---|
| B1 / B2 / B3 | `published_at` missing, `event_id uuid` vs String, self-referencing placeholder | Fixed — context boots under `ddl-auto: validate` against a migrated database |
| 4.1 | PLATFORM_FEE wallet never resolved → capture fails | Fixed — `SplitSnapshot.ComputedSplit.resolvePlatformFee` + `PaymentIntentService.platformFeeWallet` |
| 4.2 | Declined authorization rolled back | Fixed — FAILED + event commit, 402 raised after the transaction |
| 4.3 | Webhook retries loop at attempt 1 | Fixed — `Task.nextAttempt()` + `WebhookRetryRouter` carry attempt + 1; DLQ reachable |
| 4.4 | Relay `FOR UPDATE SKIP LOCKED` in a read-only transaction | Fixed — one READ_COMMITTED relay transaction around lock, publish and mark |
| 4.5 | Refresh-token family revocation | Fixed — rotation stays in the family; revocation commits in its own transaction (the old code also rolled the revocation back) |
| 4.6 | Filter rejections return 500 | Fixed — `ApiProblemFilter` + `ProblemResponseWriter`, security entry point / access-denied handlers, `AccessDeniedException` → 403 in the advice |
| 4.7 | Rotated API keys never expire | Fixed — `ApiKey.isUsable`, expiry carried in the Redis record, 60 s sweep, rotate guard |
| 4.8 / 4.9 / 4.10 | correlation_id in payload, chaos gating in the attempt executor, reconciliation summary | Open (not part of the blocker set) |
| P2 items closed in passing | `Retry-After` is now an HTTP header; Kafka offset commits after all endpoint attempts of a record; `payflow_outbox_oldest_pending_age_seconds` is a live gauge; chaos delay header parse error is a 400 problem | Fixed |

---

## 1. Executive Summary

**All requirements are NOT yet met.** Of 68 traced requirement items (FR-1…FR-7, NFR 7.1–7.6), 29 PASS, 25 PARTIAL, 7 FAIL, and 7 are NOT IMPLEMENTED (the entire React frontend, FR-7.1–7.7).

| Group | PASS | PARTIAL | FAIL | Not implemented |
|---|---|---|---|---|
| FR-1 Onboarding & API keys (10) | 7 | 1 | 2 | — |
| FR-2 Ledger & wallets (7) | 6 | 1 | — | — |
| FR-3 Payments & splits (9) | 4 | 3 | 2 | — |
| FR-4 Idempotency & concurrency (10) | 5 | 5 | — | — |
| FR-5 Outbox & webhooks (11) | 2 | 7 | 2 | — |
| FR-6 Reconciliation (7) | 4 | 3 | — | — |
| FR-7 Dashboard & chaos (8) | — | — | 1 (FR-7.8) | 7 |
| NFR 7.1–7.6 (6) | 1 | 5 | — | — |
| **Total (68)** | **29** | **25** | **7** | **7** |

The engine layer is genuinely solid — split arithmetic is machine-verified, the ledger posting path, wallet locking, optimistic-retry, idempotency record shape and the reconciliation batch all match the PRD. What is broken is concentrated in five defects that kill the end-to-end money path and the webhook lifecycle, plus a set of wire-contract breaks in the servlet-filter layer.

**Five defects that must be fixed before the PRD is met (P0/P1):**

1. **The application cannot start** against its own schema with `ddl-auto: validate` — two entity/DDL mismatches and one self-referencing YAML placeholder (§3).
2. **No capture can ever succeed** — the mandatory PLATFORM_FEE split rule has no destination wallet and nothing resolves it (§4.1).
3. **Webhook retries loop forever at attempt 1** — DLQ is unreachable (§4.3).
4. **The outbox relay cannot publish** — `FOR UPDATE SKIP LOCKED` runs in a read-only transaction (§4.4).
5. **Filter-level errors return 500, not 400/401/403/409/422** — the idempotency, auth and chaos rejections never reach the RFC 7807 handler (§4.6).

---

## 2. Verification Method and Evidence Base

1. **Requirement extraction.** Every FR (1.1–7.8), the RBAC matrix (3.2), all 6 stories, the transition matrix (§6), NFRs (7.1–7.7), the 20-code error catalog (7.6), all 20 edge cases (E1–E20) and KPIs K1–K9 were enumerated from the PRD.
2. **Module deep trace.** Three verification passes covered every class in `tenancy/`, `security/`, `idempotency/`, `ledger/`, `payment/`, `outbox/`, `reconciliation/`, `common/`, `application.yml`, the migration DDL and all 15 test classes, each requirement mapped to file:line evidence.
3. **Independent re-verification.** Every critical finding was re-confirmed by direct reading of the cited code in this session (not accepted on the first pass's word). Confirmed verbatim: decline-rollback throw (`PaymentIntentService.java:127-135`), fee-leg null wallet chain (`SplitRuleService.java:75-77` → `SplitSnapshot.java:64` → `WalletLockManager.java:36-37` → `LedgerPostingService.java:59-61`), refresh `familyId` re-generation (`AuthService.issue`), retry envelope without increment (`RetryEnvelope` + `WebhookDeliveryListener.java:64,86-88` + `WebhookRetryListeners.run`), relay `lockPending` without a `@Transactional` override (`OutboxEventRepository.java:19-21`), payload without `correlation_id` (`OutboxService.java:37-40`), filter-thrown `ApiProblemException extends RuntimeException` (`ApiProblemException.java:10`), `Retry-After` rendered only as body property (`GlobalExceptionHandler.java:33`), mutating-bucket regex gap (`RateLimitFilter.java:29-30`), ungated `chaos_mode` (`WebhookAttemptExecutor.java:74`), reconciliation run summary selecting `je.status` instead of exit code (`ReconciliationController.java:33-56`).
4. **Entity ↔ DDL cross-check.** A scripted comparison of all 11 `@Entity` classes against `V1__payflow_schema.sql` (name and type level) plus enum-mapping audit (all enums use `@Enumerated(EnumType.STRING)`; `secret_encrypted bytea ↔ byte[]` is compatible).
5. **Execution.** `mvn -o test`: 37 tests, 0 failures, 0 errors. `verify_prd_math.py`: all checks pass. Integration tests not executable here (no Docker) — and see §3 for why they would fail at context startup today.

---

## 3. P0 — Startup blockers (application cannot boot as shipped)

| # | Defect | Evidence | Effect |
|---|---|---|---|
| B1 | `OutboxEvent` maps `published_at` but `outbox_events` DDL has no such column | `OutboxEvent.java:45-46` vs `V1__payflow_schema.sql:251-264` (the entity follows the *uploaded reference* schema, which has `published_at`; the consolidated repo DDL dropped it) | Hibernate `validate` fails: `missing column [published_at]` → Spring context startup failure for the app and every integration test |
| B2 | `WebhookDeliveryLog.eventId` is `String` (varchar) but DDL is `event_id uuid NOT NULL` | `WebhookDeliveryLog.java:23-24` vs `V1:293` | Hibernate `validate` fails: `wrong column type` → same startup failure |
| B3 | `application.yml:57` is a self-referencing placeholder: `enabled: ${payflow.chaos.enabled:false}` | `application.yml:56-57`; all ITs mask it by overriding the property (`IntegrationTestBase`) | Circular placeholder reference at binding time → startup failure in any non-override context (plain `java -jar` without `PAYFLOW_CHAOS_ENABLED`). `docker-compose.yml` masks it via an explicit env override — and defaults chaos to **true**, while the PRD requires chaos off in production profile |

Fix shape: add `published_at timestamptz` to `outbox_events` (or drop the field — but `markPublished` semantics favor adding it), align `event_id` to `uuid` (or `varchar`), replace line 57 with a literal `false`.

---

## 4. P1 — Functional defects confirmed in code

### 4.1 Capture is broken end-to-end (FR-3.5 FAIL; FR-3.6 unreachable in practice)
`SplitRuleService` enforces `PLATFORM_FEE` rules with **no** destination wallet (`in.destinationWalletId() != null` → reject, and DDL `split_rules_dest_wallet` forces `destination_wallet_id NULL`). Nothing ever resolves "the platform `PLATFORM_FEE` wallet in that currency" (FR-3.3 rule 2). Consequence chain for every capture:
1. `SplitSnapshot.compute` emits the fee leg with `walletId = null` (`SplitSnapshot.java:60-66`);
2. `touchedWallets` contains `null` → `WalletLockManager.lockAll` NPEs in `Comparator.naturalOrder()` (`PaymentIntentService.java:153-158`, `WalletLockManager.java:36-38`);
3. without the NPE, `LedgerPostingService.post` rejects the leg: "A leg is either a wallet leg or an external leg" (`LedgerPostingService.java:59-61`).

Every capture fails with 500; `capture_transaction_id`/`escrow_amount` are never persisted; settle (FR-3.6) and refund-from-SETTLED are unreachable. Unit tests pass because `LedgerPostingServiceTest` constructs fee legs with explicit wallet ids and `SplitCalculatorTest` never reaches the posting path. Fix: resolve the fee destination to the platform org's `PLATFORM_FEE` wallet in the intent currency at capture time, and filter null wallet ids out of the lock set.

### 4.2 Declined authorization does not commit FAILED state or event (FR-3.2 clause FAIL)
`pm_test_decline` sets `FAILED`, saves, appends `payment_intent.failed`, then **throws `ApiProblemException(PAYMENT_DECLINED)` inside the `TransactionTemplate` callback** (`PaymentIntentService.java:127-135`). The rollback erases the state change and the outbox row; the PRD requires the 402 *and* the committed `FAILED` + event (matrix row 3, Story on E10/G4). Fix: commit, then throw after the transaction (the LLD orchestrator pattern).

### 4.3 Webhook retry chain never advances (FR-5.7 FAIL; D5-related uniqueness unenforceable)
`WebhookDeliveryListener.runAttempt` and `WebhookRetryListeners.run` both republish `new RetryEnvelope(task, …)` — the **same** `Task` object with `attemptNumber = 1` (`WebhookDeliveryListener.java:64,85-88`; `RetryEnvelope.java:12-13` wraps the original task; no `attemptNumber + 1` exists anywhere in `src/main`). Result: every failure re-enters `payflow.webhooks.retry.1m` at attempt 1 forever — attempts 2–5 never happen, `DEAD_LETTERED` and `payflow.webhooks.dlq` are unreachable, and `WebhookRetryPolicy` timings (1m/5m/30m/2h, chaos 1/5/30/120 s — themselves exact and unit-tested) never execute as a schedule. `WebhookRetryIT` masks this by asserting only ≥3 log rows and explicitly deferring the full 156 s chain to a CI stage that does not exist. Fix: carry `attemptNumber + 1` in the envelope and add a full-chain test.

### 4.4 Outbox relay cannot publish (FR-5.4 FAIL; D8 FAIL)
`OutboxEventRepository.lockPending` is a native `SELECT … FOR UPDATE SKIP LOCKED` with **no `@Transactional` override** (`OutboxEventRepository.java:19-21`). Spring Data JPA wraps derived/native read methods in the inherited `@Transactional(readOnly = true)` → PostgreSQL rejects `FOR UPDATE` in a read-only transaction (SQLSTATE 25006) → every poll with PENDING rows throws before publishing; rows stay `PENDING` forever. Even if it executed, `relay()` is not transactional (`OutboxRelay.java:52-58`), so row locks release before `kafka.send` and concurrent relays can double-poll. Two secondary effects: the health indicator flips `DOWN` and the `Retry-After`-style recovery never happens. Fix: annotate the method (or wrap the batch in one short transaction) per LLD D8, and keep mark-after-ack.

### 4.5 Refresh-token family revocation is broken (FR-1.5 FAIL)
`AuthService.refresh` marks the presented row `USED`, then `issue(user)` generates a **fresh `familyId` for every token** (`AuthService.issue`: `UUID familyId = UUID.randomUUID()`). `revokeFamily(userId, familyId)` therefore revokes only the presented (ancestor) row; the descendant token — sitting in a different family — remains `ACTIVE`. Reuse of a rotated token does **not** revoke the chain, contradicting FR-1.5 and the shipped IT's own expectation (`IdempotencyHttpIT` refresh-reuse scenario). Storage itself is correct (SHA-256 `token_hash`, 7-day TTL, `REFRESH_TOKEN_REUSED` 401). Fix: propagate the presented row's `familyId` into `issue` on rotation.

### 4.6 Filter-layer rejections return HTTP 500 (FR-4.1/4.3/4.10, FR-1.9, FR-7.8 wire contracts broken)
`ApiProblemException` is a plain `RuntimeException` (`ApiProblemException.java:10`). The MVC `@RestControllerAdvice` never sees exceptions thrown in servlet filters, and no `ExceptionHandlerFilter`/`FilterRegistrationBean` exists — so these land in the container's `/error` path as **500 with Boot's default JSON (no RFC 7807 `code` field)**:
- missing/malformed `Idempotency-Key` → 500 instead of `400 IDEMPOTENCY_KEY_REQUIRED` (`IdempotencyFilter.java:68`);
- same key different fingerprint → 500 instead of `422 IDEMPOTENCY_KEY_REUSED` (`:83-85`);
- `IN_PROGRESS` → 500 instead of `409 IDEMPOTENCY_IN_PROGRESS` (`:91,95`);
- Redis outage on a financial mutation → 500 instead of `503 DEPENDENCY_UNAVAILABLE` (idempotency lookup and `RateLimitFilter` REDIS_DOWN branch);
- unknown/revoked API key → 500 instead of `401 UNAUTHENTICATED` (breaks E19's "within 1 second" contract even though the cache eviction itself is correct);
- chaos header while chaos disabled → 500 instead of `403 CHAOS_DISABLED` (`ChaosDelayFilter.java:42`).

The RBAC/service layer is unaffected: `WALLET_BUSY`, `INVALID_STATE_TRANSITION`, `PAYMENT_DECLINED`, 404s etc. are raised in controllers/services and render correctly. Fix: write the problem response inside the filters (as `RateLimitFilter`'s 429 branch already does) or add an `ExceptionHandlerFilter` at the head of the chain.

### 4.7 Rotated API keys never expire (FR-1.8 FAIL)
`rotate()` sets the old key's `expires_at = now + 24 h` correctly, but nothing ever flips status to `EXPIRED` (`expire()` and `findByStatusAndExpiresAtBefore` are dead code) and `ApiKeyService.byHash` filters only `status = ACTIVE` — ignoring `expires_at`. A rotated-out key authenticates indefinitely. Fix: check `expires_at` in the authenticator + a scheduled flip.

### 4.8 Correlation never reaches the merchant (FR-5.6/NFR 7.5)
The outbox payload contains `id/type/created_at/organization_id/data` but **no `correlation_id`** (`OutboxService.java:37-40`), the relay adds no Kafka headers, and the delivery listener reads a field that does not exist → `X-Correlation-ID: ""` on every webhook. The DB column `outbox_events.correlation_id` is populated; every hop after it is broken. Fix: add `correlation_id` to the payload (or a Kafka header) and propagate it into `Task`.

### 4.9 FR-7.8 chaos gating violations
`WebhookAttemptExecutor.java:74` honors `chaos_mode = FAIL_500` **without any `payflow.chaos.enabled` check** (the `ChaosGuard` is absent from that class); combined with B3, chaos behavior can be active where the PRD forbids it. The `ChaosDelayFilter`'s 403 also never renders as RFC 7807 (see 4.6).

### 4.10 Reconciliation run summary incomplete via API (FR-6.4 PARTIAL)
`GET /v1/reconciliation/runs` selects `je.status` (BatchStatus — always `COMPLETED`) instead of `exit_code`, so `COMPLETED_WITH_ANOMALIES`/`FAILED` never surface, and `transactions_checked` is absent from the response. The correct `exit_code` is written by the job listener (proven by the IT) but not read back. Additional FR-6.5 gap: the findings query's inner `JOIN wallets` drops `UNBALANCED_TRANSACTION` rows (`wallet_id IS NULL`) for organization roles.

---

## 5. P2 — Spec-conformance deviations (work, but not to spec)

| Area | Deviation | Evidence |
|---|---|---|
| FR-4.6 / LLD D7 | No 4 s total lock-acquisition deadline; N wallets × 2 s wait can exceed the 10 s lease budget | `WalletLockManager.java:25-26` (only WAIT/LEASE) |
| LLD §7.2 | Lock order uses `UUID.compareTo`; LLD requires canonical-string order (JVM vs PostgreSQL byte order disagree) | `WalletLockManager.java:37` |
| LLD D3 (write side) | Ledger rows carry the *wallet-owner* org for wallet legs, not the initiating org (read side complies via ownership-check-first, so behavior is correct) | `LedgerPostingService.java:94-98` |
| LLD D4 | No `entry_seq`; backstop implemented as partial unique indexes on external legs + `ux_payment_intents_idem` — satisfies FR-4.5 for CAPTURE/REFUND/WITHDRAWAL/CREATE; SETTLE deliberately has no DB backstop (documented in `docs/VERIFICATION.md` observation 2) | `V1:169,211-214` |
| LLD D5 | No `chain_id` and no `(chain_id, attempt_number)` uniqueness on `webhook_delivery_logs` | DDL `V1:291-313`; moot until 4.3 is fixed |
| LLD D11 | Refresh tokens live in a DB table, not Redis — deviation from the LLD, but it *satisfies the PRD's* "stored only as SHA-256 hashes" | `refresh_tokens` DDL `V1:52-64` |
| LLD D12 | `split_snapshot` JSONB present; `state_history` column absent — history derived from outbox events at read time (no `from/to/action` detail) | `PaymentIntentService.java:354-362` |
| FR-4.3/4.6/4.10 | `Retry-After` on 409/422/503 is a ProblemDetail **body property**, never an HTTP header (only the 429 path sets real headers) | `GlobalExceptionHandler.java:31-33` vs `RateLimitFilter.java:70-78` |
| NFR 7.3 | `MUTATING_REGEX` matches `/v1/payment-intents` and withdrawals but **not** `/authorize|/capture|/settle|/refund` → those four take the 200/100-per-s general bucket instead of 40/20; bucket key is the SHA-256 of the bearer token, not API-key id / user id | `RateLimitFilter.java:29-30,101-107` |
| FR-3.3 | `payflow.platform-min-fee-bps: 100` config key is dead — `SplitRuleService` hardcodes `in.bps() < 100` (same value today, but the knob does nothing) | `application.yml:55`, `SplitRuleService.java:72` |
| FR-1.1/1.3 | Password minimum 12 characters is not validated (`OnboardOrganizationRequest`/`CreateUserRequest` have no constraints) | DTO records |
| FR-1.5 (minor) | JWT `kid` hardcoded `"payflow-1"` instead of the configured `payflow.jwt.kid`; `POST /v1/auth/logout` not in `permitAll` (needs an access token to log out) | `JwtService.java:58`, `SecurityConfig.java:35-41` |
| RBAC matrix row 1 | API-key management denies `PLATFORM_ADMIN` (`MERCHANT_ADMIN, DEVELOPER`), the matrix allows PA; PA also cannot cross-org *read* payment intents | `ApiKeysController.java:27` |
| FR-3.8 | Intent list has no cursor pagination (`PageRequest.of(0, limit)` first page only) | `PaymentIntentRepository.pageByOrg` |
| FR-2.2 | ArchUnit enforces the `LedgerEntryRepository` half of the single-posting-path rule but not the `cached_balance` half (only package-private `Wallet.credit/debit` guards it); `LedgerPostingService.post` is not tx-mandatory | `ArchitectureTest.java:35-47` |
| FR-2.3 | The app role restriction is correct in DDL, but `docker-compose.yml` connects as `payflow_owner`, making the REVOKE inert in the reference deployment (the role-agnostic trigger still protects); the PRD-mandated UPDATE/DELETE-as-both-roles test is absent | `docker-compose.yml:63-64` |
| FR-5.4/E9 | No consumer dedupe on `event_id` (`countByEventIdAndEndpointId` declared, never called) — at-least-once duplicates reach merchants | `WebhookDeliveryLogRepository.java:27` |
| FR-5.5 | Kafka offset acknowledged **before** attempts complete (`onEvent` acks immediately after submitting virtual threads; concurrent acks from worker threads; retry-topic publish unawaited) | `WebhookDeliveryListener.java:68-70,90-92` |
| FR-5.10 | Relay has no 1 s→30 s doubling backoff (re-polls every 500 ms); `payflow_outbox_oldest_pending_age_seconds` gauge is registered against a boxed value once and never updates | `OutboxRelay.java:52,63` |
| FR-5.11 | First-attempt ordering not actually preserved: per-endpoint attempts dispatched to concurrent virtual threads before the next record is consumed | `WebhookDeliveryListener.java:68` |
| NFR 7.5 | Missing metrics: `payflow_ledger_postings_total`, `payflow_idempotency_replays_total`, `payflow_idempotency_conflicts_total`, `payflow_wallet_lock_wait_seconds`; no Kafka health indicator (health shows db, redis, outbox_relay only); no Grafana dashboard/alert-rule provisioning files | grep of `src/main` + `application.yml:84-86` |
| FR-5.1 | No webhook-endpoint management API exists (create/list/disable/chaos-toggle): max-5-per-org, one-time secret reveal, and event-type catalog validation are unenforceable; endpoints are created only from test code. SsrfGuard defaults to dev when no profile is active (fail-open) and blocks `127.0.0.1` even in dev | grep for controllers; `SsrfGuard.java:22` |
| NFR 7.4 | No log-scrubbing test (`sk_test_`/`whsec_`/`Authorization` grep) and no automated tests for RBAC denials (PRD: every denied case has a test) | test tree |
| FR-6.2 | Wallet processor re-reads the ledger sum it already read (double scan per wallet); a wallet both negative and mismatched yields only `NEGATIVE_BALANCE` | `WalletCheckProcessor.java` |
| E11 (race) | Refund balance pre-flight runs before locks/tx; a concurrent debit in the window yields a CHECK violation → 500 instead of `422 INSUFFICIENT_BALANCE` (sequential case is correct) | `PaymentIntentService.java:274-289` |

---

## 6. SQL source verification (uploaded V1/V2 vs implemented schema)

The repo's `V1__payflow_schema.sql` (356 lines) is a consolidated evolution of the uploaded reference (`V1__init_schema.sql` 489 lines + `V2__reconciliation_findings.sql` 35 lines). Domain coverage is complete and PRD-faithful:

| PRD need | Reference schema | Implemented schema | Verdict |
|---|---|---|---|
| FR-1.1/1.2 tenancy | `organizations` (+`kind`), `users` | `organizations` (no `kind`), `users`, role/email checks preserved | Equivalent |
| FR-1.5 refresh tokens | *(absent — LLD D11 put them in Redis)* | `refresh_tokens` table, SHA-256 hash, family, status | Implementation superset — satisfies FR-1.5 |
| FR-1.6 API keys | hash/prefix/last4 + prefix-format CHECKs | Same core; drops 3 cosmetic CHECKs | Equivalent |
| FR-2.1 wallets | unique (org,type,currency), `cached_balance` CHECK ≥ 0, `version` | Identical | Equivalent |
| FR-3.3 split rules | `rule_value BIGINT`, `status ACTIVE/INACTIVE` | Richer: `destination_type`, `bps`/`fixed_amount` split, `ordinal`, `active`, PLATFORM_FEE→NULL-wallet constraint | Equivalent (see 4.1 for the consumer gap) |
| FR-3.1 snapshot | `split_snapshot`/`state_history` JSONB | `split_snapshot` JSONB + `capture_transaction_id`/`escrow_amount` columns; no `state_history` | Partial (D12) |
| FR-2.2/2.4 ledger | `transaction_group_id` + `entry_seq` + NOT NULL idem columns | `transaction_id` (D1), partial unique backstop indexes instead of `entry_seq` | Equivalent for FR-4.5 |
| FR-2.3/2.4 triggers | immutability + deferred zero-sum + TRUNCATE guard + REVOKE | Identical semantics | Equivalent |
| FR-5.3 outbox | incl. `organization_id`, `published_at` | Dropped `organization_id`, `published_at`, `aggregate_type`; entity still maps `published_at` | **Mismatch → B1** |
| FR-5.8 delivery logs | `chain_id`, `request_headers` | Neither column; `event_id` type diverges from entity | **Mismatch → B2**; D5 gap |
| FR-6.x findings | `V2` with `organization_id`, delta CHECK | `reconciliation_findings` merged into V1 (run_id, no org column — reporting joins via wallets) | Equivalent with noted FR-6.5 join gap |

**Conclusion:** the implemented schema satisfies the PRD wherever it deviates from the reference schema; the two places it breaks are entity↔DDL drift (B1, B2), not PRD gaps.

---

## 7. Test evidence

| Evidence | Result |
|---|---|
| `mvn -o test` (9 unit classes: Architecture, ErrorCode, Fingerprinter, LedgerPostingService, SsrfGuard, WebhookRetryPolicy, WebhookSignature, SplitCalculator, JwtService) | **37/37 PASS** (0 failures, 0 errors, 0 skipped) |
| `scripts/verify_prd_math.py` (worked examples, 4 money flows, 20,000-case split property test, retry/TTL arithmetic) | **ALL CHECKS PASSED** |
| `ArchitectureTest` (single posting path deps, no-float rule, idempotency POJO rule) | PASS |
| Testcontainers ITs (6 classes: IdempotencyHttpIT, SplitPaymentFlowIT, WithdrawalConcurrencyIT, WebhookRetryIT, ReconciliationIT + base) | **Not executed** (no Docker in sandbox). Static reading predicts: withdrawal/concurrency tests pass; SplitPaymentFlowIT and two IdempotencyHttpIT scenarios fail (findings 4.1, 4.2); every IT fails at context startup until B1/B2/B3 are fixed |
| JaCoCo line-coverage gate (K9) + GitHub Actions `ci.yml` (unit tests → `mvn verify` → reports) | Configured in `pom.xml:210-239` and `.github/workflows/ci.yml`; the workflow file could not be pushed to GitHub earlier (GitHub App lacks the Workflows permission — pending, unrelated to code) |

KPI status: K1 (load test) not implemented; K2/K4 structurally enforced and covered by ITs (unexecuted); K3/K5/K6/K7/K8 IT-dependent (unexecuted); K9 gate configured.

---

## 8. PRD scope not implemented

1. **FR-7.1–7.7 — the entire React dashboard** (no `package.json`, no frontend source): money formatting helper, analytics, payment detail, management pages, webhook inspector, chaos toolbar. Backend support for FR-7.8 exists partially.
2. **Webhook endpoint management API** (FR-5.1 lifecycle: create ≤5/org, secret shown once, event-type validation, chaos toggle).
3. **Load test for K1** (p99 < 200 ms at 50 mutating rps + 200 read rps).
4. **Grafana dashboard + Prometheus alert rules** as provisioned artifacts (metrics partially exist in code).
5. **FR-2.3's mandated immutability test** (UPDATE/DELETE as app and owner roles) and the **log-scrubbing test**.

---

## 9. Verdict per source document

| Source | Verdict | Summary |
|---|---|---|
| PRD functional requirements | **NOT fully met** | 29/68 pass, 25 partial, 7 fail, 7 not implemented. The ledger, split math, idempotency mechanics and reconciliation core meet the PRD; the payment capture path, webhook retry lifecycle, relay, refresh family and filter wire-contracts do not |
| PRD error/event catalog | Met at the code level | All 21 codes (20 + LLD D9) with correct statuses and RFC 7807 shape in the MVC layer; broken only where filters throw (4.6) |
| LLD decisions D1–D12 | 6 conformance, 3 partial, 3 missing | D1, D2, D6, D9, D10 conform; D11 deviates (defensibly, toward the PRD); D3/D4/D12 partial; **D5, D7, D8 missing** |
| Reference SQL (V1+V2) | Superseded faithfully | Consolidated schema preserves every PRD-relevant constraint; two entity↔DDL drifts block startup (B1, B2) |
| HLD (repo) | Followed | Modular package architecture, filter topology (with chaos-order deviation), DB-backstop mechanism per `docs/VERIFICATION.md` observation 2 |

**Bottom line:** six concrete fixes — (1) schema/entity alignment + YAML placeholder, (2) resolve the PLATFORM_FEE wallet at capture, (3) commit-then-throw for declined authorization, (4) increment the retry attempt number, (5) give the relay a real transaction, (6) render filter rejections as RFC 7807 — would eliminate all 7 FAIL verdicts (plus roughly half the PARTIALs once the correlated header/summary fixes land) and make every integration test runnable; the remainder of the gap is the frontend and the P2 conformance list above.
