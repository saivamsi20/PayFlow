# PayFlow — Six Blocker Fixes (2026-12-01)

| Field | Value |
|---|---|
| Scope | The six blockers reported for `payflow-server` (startup, capture, declined authorize, webhook retries, outbox relay, filter error contract + refresh family + API-key expiry) |
| Baseline | Could not start: `ddl-auto: validate` rejected the schema and `application.yml` had a circular placeholder; 37 unit tests passing; integration tests never runnable |
| Result | Context boots against a migrated PostgreSQL 16; **76/76 tests pass** (69 unit + 7 against a real PostgreSQL, no Docker/Redis/Kafka needed); all six blockers fixed plus four start-up defects found while booting |
| Verification environment | Maven 3.9.9 offline, Corretto 21, PostgreSQL 16.4 on `127.0.0.1:5433` (Flyway + Hibernate `validate` + real service calls). Testcontainers ITs still require Docker and were not executed here |

---

## 1. Blocker 1 — Application cannot start (`ddl-auto: validate` + YAML placeholder)

**Root causes**
- `application.yml:57` referenced itself: `enabled: ${payflow.chaos.enabled:false}` → Spring `CircularPlaceholderException` on every boot that does not override the property (the integration tests masked it).
- `outbox_events` DDL had no `published_at` while `OutboxEvent` maps it.
- `webhook_delivery_logs.event_id` was `uuid` but the entity (and every `evt_…` id) is a string.
- Found while booting: `api_keys.key_hash`, `refresh_tokens.token_hash` and every `currency` column were `char(n)` (PostgreSQL `bpchar`) while the entities expect `varchar(n)`; `webhook_endpoints.url` is `text` but mapped as `varchar(255)`; `organizations.name` is `NOT NULL` but mapped nullable; many varchar lengths differed.

**Changes**
- `application.yml`: `enabled: ${PAYFLOW_CHAOS_ENABLED:false}`; `docker-compose.yml` and `README.md` use `PAYFLOW_CHAOS_ENABLED` (relaxed binding → `payflow.chaos.enabled`).
- `V1__payflow_schema.sql`: `published_at timestamptz` added; `event_id varchar(64)`; `char(n)` → `varchar(n)` for the six currency/hash columns.
- Entities aligned with the DDL: `WebhookDeliveryLog.eventId` `length = 64`; `WebhookEndpoint.url` `columnDefinition = "text"`; `Organization` explicit columns, `name` `NOT NULL` `length = 120`; `length` set on every enum/string column to the DDL width (`ApiKey`, `PaymentIntent`, `RefreshToken`, `SplitRule`, `UserAccount`, `Wallet`, `LedgerEntry`, `OutboxEvent`, `WebhookDeliveryLog`, `WebhookEndpoint`).

**Evidence**: `ApplicationYamlPlaceholderTest` (3), `LocalPostgresFixesTest.schemaPassesHibernateValidationAndCarriesTheFixedColumns`; `SchemaCompare` over all 11 entities × the migrated schema reports zero mismatches.

## 2. Blocker 2 — Capture always fails (PLATFORM_FEE leg has no wallet → NPE in lock ordering)

**Root cause**: `split_rules_dest_wallet` forces `destination_wallet_id NULL` for `PLATFORM_FEE` (by design), `SplitSnapshot.compute` emitted that leg with `walletId = null`, and `capture()` collected it into `lockAll(...)` → `Comparator.naturalOrder()` NPE. Nothing resolved "the platform fee wallet in the intent currency" (FR-3.3 rule 2, DDL comment).

**Changes**
- `SplitSnapshot.ComputedSplit.resolvePlatformFee(UUID)`: routes PLATFORM_FEE legs to the given wallet, fails fast if any other leg has no wallet; `walletIds()` helper.
- `WalletRepository.findByTypeAndCurrency`; `PaymentIntentService.platformFeeWallet(currency)` resolves the single PLATFORM_FEE wallet (only `PlatformBootstrap` creates that type).
- `PaymentIntentService.capture` resolves the fee leg before locking, so the platform fee wallet is locked in sorted order with the others and credited in the posting.

**Evidence**: `SplitCalculatorTest` (4 new), `LocalPostgresFixesTest.captureRoutesThePlatformFeeLegToThePlatformWalletAndLocksIt` — 100000 INR → DEBIT payer 100000, CREDIT platform fee wallet 2000, CREDIT merchant escrow 98000, zero-sum, platform wallet in the lock set.

## 3. Blocker 3 — Declined authorize rolls back the FAILED state and event

**Root cause**: `throw new ApiProblemException(PAYMENT_DECLINED)` inside the `TransactionTemplate` callback → rollback of `state = FAILED` and of `payment_intent.failed`; the intent stayed `CREATED`.

**Change**: `authorize()` returns an `AuthorizeOutcome`; the decline branch commits `FAILED` + outbox row and the 402 (`PAYMENT_DECLINED`, with `payment_intent_id`) is raised after the transaction returns. A replay with the same Idempotency-Key gets the cached 402; a second decline is a 409 `INVALID_STATE_TRANSITION`.

**Evidence**: `LocalPostgresFixesTest.declinedAuthorizationCommitsFailedStateAndEventBeforeThe402` (state and outbox rows read back in a fresh transaction). Red check: reverting to the in-transaction throw makes this test fail.

## 4. Blocker 4 — Webhook retries loop at attempt 1 forever, DLQ unreachable

**Root cause**: both listeners republished `new RetryEnvelope(task, …)` with the *same* task (`attemptNumber = 1`), so every retry executed and logged as attempt 1 and `nextTopic(1)` sent it back to `retry.1m`. Also, the first-attempt listener acknowledged the Kafka offset before the attempts ran and let worker threads acknowledge the same record.

**Changes**
- `WebhookDeliveryListener.Task.nextAttempt()`; new `WebhookRetryRouter.afterFailure(task, endpointId)` publishes the envelope with attempt + 1 to `nextTopic(failed.attemptNumber())` (1m → 5m → 30m → 2h) and sends the fifth failure to `payflow.webhooks.dlq`.
- `WebhookDeliveryListener`: waits for every endpoint attempt of a record, then acknowledges once; malformed records are dead-lettered; `WebhookRetryListeners` uses the router, stops its worker on `@PreDestroy`.
- `WebhookAttemptExecutor` now actually uses the configured `payflow.webhooks.attempt-timeout-ms` (it was hard-coded to 5000).

**Evidence**: `WebhookRetryRouterTest` (5): attempt 1 → `retry.1m` with attempt 2 … attempt 4 → `retry.2h` with attempt 5, attempt 5 → DLQ; chaos schedule 1 s.

## 5. Blocker 5 — Outbox relay cannot publish (`FOR UPDATE SKIP LOCKED` in a read-only transaction)

**Root cause**: `outbox.lockPending()` ran outside any transaction; Spring Data wraps repository reads in `@Transactional(readOnly = true)` → PostgreSQL SQLSTATE 25006. The later `markPublished` used a second transaction, so locks were released before the publish anyway.

**Change**: `OutboxRelay.relay()` runs one READ_COMMITTED `TransactionTemplate` (15 s) around `lockPending(100)` → `kafka.send(...).get(5 s)` → `event.markPublished()` (managed entity, flushed on commit); a broker failure marks only the acked prefix and leaves the rest `PENDING`; health and the oldest-pending-age gauge (now a live `AtomicLong`) update after each poll. A `KafkaPublisher` port keeps the relay testable without a broker.

**Evidence**: `OutboxRelayTest` (5: order of `getTransaction → lockPending → commit`, publish-then-mark, broker failure keeps rows PENDING and reports DOWN, acked prefix, recovery) and `LocalPostgresFixesTest.outboxRelayLocksPublishesAndMarksInsideAWriteTransaction` against PostgreSQL (status `PUBLISHED`, `published_at` set).

## 6. Blocker 6 — Filter rejections return 500; refresh-token family revocation and API-key expiry broken

### 6a. RFC 7807 from the filter chain
**Root cause**: `ApiProblemException` thrown in servlet filters / Spring Security never reaches `@RestControllerAdvice`; `@PreAuthorize` denials were caught by the advice's `Exception` handler as 500; the security entry point wrote a hand-rolled partial body; `Retry-After` existed only as a JSON member.

**Changes**
- `ProblemDetails` builds the OpenAPI `Problem` document (`type` `https://payflow.dev/problems/<slug>`, `title`, `status`, `detail`, `instance`, `code`, `correlation_id`, extension members in snake_case: `short_wallet_ids`, `rule_number`, `errors`).
- `ProblemResponseWriter` writes it for filters and security handlers (`X-Correlation-ID`, `WWW-Authenticate: Bearer` on 401, `Retry-After` header when the code carries it).
- `ApiProblemFilter` (`@Order(HIGHEST_PRECEDENCE + 1)`, just inside the correlation filter) renders `ApiProblemException` from anywhere in the chain and turns unexpected filter failures into a 500 problem without leaking details.
- `SecurityConfig` entry point / access-denied handlers use the writer; `GlobalExceptionHandler` shares the same document + headers, maps `AccessDeniedException` → 403 and unreadable JSON → 400; `RateLimitFilter` 429 goes through the filter with `X-RateLimit-*` headers; `ChaosDelayFilter` header parse error is a 400 problem.

**Evidence**: `ProblemResponseWriterTest` (6), `ApiProblemFilterTest` (7: 400/401/409/429/500/pass-through/403), `ErrorContractHttpIT` (5, Testcontainers, for CI).

### 6b. Refresh-token family
**Root causes**: `issue()` minted a new `familyId` on every rotation, so reuse revoked only the ancestor; and the revocation ran inside the `@Transactional` `refresh()` that then threw, so it was rolled back as well.

**Changes**: `AuthService.issue(user, familyId)`; rotation stays in the presented row's family; single use via `claimForRotation` (conditional `UPDATE … WHERE status = 'ACTIVE'`); `revokeFamily` runs in its own `REQUIRES_NEW` transaction so the 401 cannot undo it; a lost race is treated as reuse.

**Evidence**: `LocalPostgresFixesTest.refreshRotationStaysInOneFamilyAndReuseRevokesItDurably`, `logoutRevokesTheWholeFamily`. Red check: restoring the fresh-family `issue` makes the test fail on the family id.

### 6c. API-key expiry
**Root cause**: `byHash` filtered only `status = ACTIVE`; `expires_at` was never checked and the EXPIRED sweep never ran; the Redis record carried no expiry.

**Changes**: `ApiKey.isUsable(now)`; `byHash` returns only usable keys; `ApiKeyRecord` carries `expiresAt` (checked on cache hits, stale entry evicted); `ApiKeyService.expireOverdue()` (`@Scheduled` every 60 s, marks `EXPIRED`, evicts cache); `rotate()` refuses keys that are not ACTIVE or already rotating and evicts the old key's cache.

**Evidence**: `ApiKeyRecordTest` (2), `LocalPostgresFixesTest.rotatedApiKeyIsRejectedOnceItsGracePeriodEnds`.

---

## 7. Additional start-up defects found while booting against PostgreSQL (all fixed)

| Defect | Symptom | Fix |
|---|---|---|
| `String` bound to `jsonb` | `column "split_snapshot"/"payload"/"event_types" is of type jsonb but expression is of type character varying` on the first insert | `PostgresJsonbJdbcType` binds JSON text with `Types.OTHER`; applied via `@JdbcType` to `PaymentIntent.splitSnapshot`, `OutboxEvent.payload`, `WebhookEndpoint.eventTypes` (no `stringtype=unspecified` needed on the JDBC URL) |
| PostgreSQL re-serialises `jsonb` (adds spaces) | `OutboxService.eventIdOf` searched for the literal `"id":"` | parses the payload with Jackson |
| `char(n)` vs `varchar(n)`, `text` url, `organizations.name` nullability | Hibernate `validate` failures after the three reported ones | see §1 |

## 8. Verification

| Check | Result |
|---|---|
| `mvn -o test` (unit + local PostgreSQL class) | **76 run, 0 failures, 0 errors, 0 skipped** — 69 unit + `LocalPostgresFixesTest` 7/7 against PostgreSQL 16.4 |
| Context boot with Flyway + `ddl-auto: validate` | Passes; `PlatformBootstrap` seeds the platform organization and its PLATFORM_FEE wallets |
| `SchemaCompare` (11 entities vs migrated schema) | 0 mismatches |
| Red checks on a scratch copy | reverting the decline commit-then-throw or the family propagation makes the corresponding PostgreSQL tests fail |
| Testcontainers ITs (`mvn verify`, needs Docker) | not executable in this sandbox; `ErrorContractHttpIT` added for CI |

Run the PostgreSQL class locally: start PostgreSQL, set `PAYFLOW_LOCAL_PG_URL` (plus `PAYFLOW_LOCAL_PG_USER` / `PAYFLOW_LOCAL_PG_PASSWORD`, defaults `payflow`), then `mvn -Dtest=LocalPostgresFixesTest test`. Without the variable the class is skipped.

## 9. Deployment notes

- `V1__payflow_schema.sql` changed. Any database that already recorded the old V1 must be recreated or repaired (`flyway repair`) before deploying; the old V1 never produced a bootable schema, so no environment should depend on it.
- `payflow.chaos.enabled` is now set through the environment variable `PAYFLOW_CHAOS_ENABLED` (default `false`); `docker-compose.yml` passes it through and still defaults to `true` for the local stack.
- Error bodies now follow the OpenAPI `Problem` schema exactly (`correlation_id`, `short_wallet_ids`, `rule_number`; `Retry-After` only as a header). Clients reading the former `correlationId` member must switch to `correlation_id`.
- Still open from the verification report (not blockers): `correlation_id` missing from the outbox payload (§4.8), chaos gating inside `WebhookAttemptExecutor` (§4.9), reconciliation run summary (§4.10), and the P2 conformance list.
