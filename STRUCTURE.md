# PayFlow — Complete File & Directory Structure

**Stack:** Java 21 · Spring Boot 3.3.5 · Spring Batch 5 · Flyway · PostgreSQL 16 · Redis 7 · Kafka (KRaft) · Bucket4j · Testcontainers
**Numbers:** 115 files · 9748 LOC total · 87 main classes (6,607 LOC) · 1,404 LOC tests · 356-line schema migration

Legend: `LOC` = lines of code. Everything lives under `com.payflow`.

```
payflow/
├── .github/
│   └── workflows/
│       └── ci.yml                          GitHub Actions CI: mvn test + ITs,
│                                          JaCoCo K9 coverage gate ≥ 85%,
│                                          Docker build
├── docs/
│   ├── HLD.md                          592  Full high-level design: system
│   │                                        context, ERD, state machines,
│   │                                        capture / idempotency / outbox /
│   │                                        reconciliation Mermaid diagrams,
│   │                                        27-endpoint API contract tables,
│   │                                        KPI test mapping, traceability matrix
│   ├── VERIFICATION.md                 175  PRD §9 six-point sign-off — all PASS,
│   │                                        incl. machine-checked arithmetic
│   │                                        (39/39 checks, 20k-case property test)
│   └── webhook-verification.md          87  FR-5.6 reference webhook signature
│                                            verifier (Python + Node snippets)
├── scripts/
│   └── verify_prd_math.py              PRD §9 point-3 arithmetic re-derivation:
│                                        integer-only split math, 20,000-case
│                                        randomized property test — 39/39 PASS
├── src/
│   ├── main/
│   │   ├── java/com/payflow/
│   │   │   ├── PayFlowApplication.java      16  Spring Boot entrypoint
│   │   │   ├── common/                     326
│   │   │   │   ├── chaos/
│   │   │   │   │   ├── ChaosDelayFilter.java   61  Fault-injection latency filter
│   │   │   │   │   │                                (chaos simulator, FR-4.7)
│   │   │   │   │   ├── ChaosGuard.java         27  Flag gate: enabled only when
│   │   │   │   │   │                                chaos.allow=true header present
│   │   │   │   │   └── ChaosProperties.java     8  Config binding
│   │   │   │   ├── correlation/
│   │   │   │   │   └── CorrelationIdFilter.java 44  X-Correlation-Id propagation
│   │   │   │   │                                     into MDC + logs
│   │   │   │   ├── error/
│   │   │   │   │   ├── ApiProblemException.java 42  RFC 7807 Problem+Json wrapper
│   │   │   │   │   ├── ErrorCode.java           48  21 domain error codes
│   │   │   │   │   └── GlobalExceptionHandler.java 63 Maps exceptions → Problem
│   │   │   │   │                                     responses, never leaks stacks
│   │   │   │   └── json/
│   │   │   │       └── Json.java                33  Shared ObjectMapper helpers
│   │   │   │                                            (JSONB read/write)
│   │   │   ├── idempotency/                586
│   │   │   │   ├── Fingerprinter.java           84  Canonical request hash
│   │   │   │   │                                    (FR-4.3 payload matching)
│   │   │   │   ├── IdempotencyFilter.java      278  Servlet filter: Redis record
│   │   │   │   │                                    lifecycle (in-flight lock, replay
│   │   │   │   │                                    of cached response, 422 mismatch)
│   │   │   │   ├── IdempotencyProperties.java   19  TTL / lock timeouts
│   │   │   │   ├── IdempotencyRecord.java       57  Redis record model + states
│   │   │   │   ├── OptimisticRetryExecutor.java 58  @Version-retry wrapper for
│   │   │   │   │                                    wallet updates
│   │   │   │   └── WalletLockManager.java       90  Redisson wallet mutex —
│   │   │   │                                        serializes concurrent touches of
│   │   │   │                                        one wallet (fail-closed on
│   │   │   │                                        Redis outage)
│   │   │   ├── ledger/                     670
│   │   │   │   ├── LedgerEntry.java            140  Immutable double-entry leg
│   │   │   │   │                                    (INSERT-only, trigger-guarded)
│   │   │   │   ├── LedgerEntryRepository.java   40  Snapshot queries for
│   │   │   │   │                                    reconciliation
│   │   │   │   ├── LedgerPostingService.java   123  ★ THE single posting path —
│   │   │   │   │                                    zero-sum check, external-leg
│   │   │   │   │                                    idempotency-key fallback (FR-4.5)
│   │   │   │   ├── Wallet.java                  99  Balance entity with optimistic
│   │   │   │   │                                    version
│   │   │   │   ├── WalletController.java       160  Fund / withdraw / list endpoints
│   │   │   │   ├── WalletRepository.java        17  Data access
│   │   │   │   └── WithdrawalService.java       91  Lock → validate → post → commit,
│   │   │   │                                        fail-closed on Redis outage
│   │   │   ├── outbox/                    1403
│   │   │   │   ├── KafkaTopicConfig.java        46  Topic creation + partitioning
│   │   │   │   ├── OutboxEvent.java             93  Transactional outbox row
│   │   │   │   ├── OutboxEventRepository.java   33  FOR UPDATE SKIP LOCKED batch
│   │   │   │   ├── OutboxRelay.java             87  Polls → publishes to Kafka
│   │   │   │   │                                    (transactional with relay cursor)
│   │   │   │   ├── OutboxRelayHealthIndicator.java 21 Liveness probe wiring
│   │   │   │   ├── OutboxService.java           57  In-transaction append API used
│   │   │   │   │                                    by payment/ledger flows
│   │   │   │   ├── RetryEnvelope.java           22  Attempt count / next-retry
│   │   │   │   │                                    metadata carried through Kafka
│   │   │   │   ├── SecretCrypto.java           100  AES-256-GCM at-rest encryption
│   │   │   │   │                                    of endpoint secrets
│   │   │   │   ├── SsrfGuard.java               53  Blocks private/loopback/link-
│   │   │   │   │                                    local targets for webhook URLs
│   │   │   │   ├── WebhookAttemptExecutor.java 138  Virtual-thread HTTP dispatch,
│   │   │   │   │                                    timeout budget, response capture
│   │   │   │   ├── WebhookDeliveryListener.java 97  Kafka consumer → signing →
│   │   │   │   │                                    delivery attempt → log
│   │   │   │   ├── WebhookDeliveryLog.java     125  Per-attempt audit record
│   │   │   │   ├── WebhookDeliveryLogRepository.java 32 Query + DLQ listing
│   │   │   │   ├── WebhookEndpoint.java        109  Registered endpoint + secret
│   │   │   │   ├── WebhookEndpointRepository.java 16 Data access
│   │   │   │   ├── WebhookRetryListeners.java  133  Backoff state machine:
│   │   │   │   │                                    1s/5s/30s/120s → DLQ → replay
│   │   │   │   ├── WebhookRetryPolicy.java      60  Pure backoff math (unit-tested)
│   │   │   │   ├── WebhookSignature.java        47  HMAC-SHA256 with timestamp
│   │   │   │   └── controller/
│   │   │   │       └── WebhookDeliveriesController.java 134 Endpoint CRUD, delivery
│   │   │   │                                            list, DLQ replay (admin)
│   │   │   ├── payment/                   1257
│   │   │   │   ├── PaymentIntent.java          144  Intent aggregate + split_snapshot
│   │   │   │   │                                    JSONB
│   │   │   │   ├── PaymentIntentRepository.java 26 Data access
│   │   │   │   ├── PaymentIntentService.java   400  ★ State machine: create →
│   │   │   │   │                                    confirm → capture → settle;
│   │   │   │   │                                    split computation from frozen
│   │   │   │   │                                    rules; FR-4.2 confirm idempotency
│   │   │   │   │                                    key; outbox events on transitions
│   │   │   │   ├── SplitRule.java              135  Rule entity + shape validation
│   │   │   │   ├── SplitRuleRepository.java     19  Data access
│   │   │   │   ├── SplitRuleService.java       222  Rule CRUD, sum-to-10000 bps
│   │   │   │   │                                    invariant, versioning
│   │   │   │   ├── SplitSnapshot.java           91  Frozen per-capture split model
│   │   │   │   └── controller/
│   │   │   │       ├── PaymentIntentController.java 140 REST: /v1/payment_intents
│   │   │   │       │                                    (create/confirm/capture/get)
│   │   │   │       └── SplitRulesController.java     80 REST: /v1/split_rules
│   │   │   ├── reconciliation/             461
│   │   │   │   ├── FindingWriter.java           49  Batch writer → findings table
│   │   │   │   ├── LedgerSnapshotReader.java    41  Nightly consistent snapshot read
│   │   │   │   ├── ReconciliationFinding.java   28  Finding model + codes
│   │   │   │   ├── ReconciliationJobConfig.java 119  Spring Batch job: reader →
│   │   │   │   │                                    processor → writer, chunked
│   │   │   │   ├── ReconciliationJobListener.java 77 Run summary persisted to
│   │   │   │   │                                    reconciliation_runs (FR-6.3)
│   │   │   │   ├── ReconciliationScheduler.java 35  Cron trigger (nightly, K8
│   │   │   │   │                                    CronJob alternative documented)
│   │   │   │   ├── WalletCheckProcessor.java    31  expected==computed balance check
│   │   │   │   └── controller/
│   │   │   │       └── ReconciliationController.java 81 Trigger + list runs/findings
│   │   │   ├── security/                   823
│   │   │   │   ├── ApiKeyAuthFilter.java        53  X-API-Key extraction
│   │   │   │   ├── ApiKeyAuthentication.java    86  Auth token (org + scopes)
│   │   │   │   ├── ApiKeyAuthenticator.java     97  SHA-256 hash lookup, prefix
│   │   │   │   │                                    lookup index, revocation check
│   │   │   │   ├── AuthHeaders.java             51  Header constant helpers
│   │   │   │   ├── JwtAuthFilter.java           58  RS256 Bearer parsing
│   │   │   │   ├── JwtService.java             103  RS256 sign/verify, rotation
│   │   │   │   │                                    hook
│   │   │   │   ├── RateLimitFilter.java        149  Bucket4j filter: per-API-key
│   │   │   │   │                                    + per-IP tiers (FR-1.5)
│   │   │   │   ├── RedisBucketProvider.java     70  Redisson-backed distributed
│   │   │   │   │                                    buckets
│   │   │   │   ├── SecurityConfig.java          83  Filter chain order:
│   │   │   │   │                                    correlation → chaos → rate →
│   │   │   │   │                                    idempotency → auth
│   │   │   │   └── UserAuthentication.java      73  JWT principal context
│   │   │   └── tenancy/                   1065
│   │   │       ├── ApiKey.java                 127  Key entity (hashed, prefix,
│   │   │       │                                    scopes)
│   │   │       ├── ApiKeyRepository.java        16  Data access
│   │   │       ├── ApiKeyService.java          115  Create/rotate/revoke, one-time
│   │   │       │                                    secret display
│   │   │       ├── AuthService.java             96  Login, refresh rotation,
│   │   │       │                                    reuse detection
│   │   │       ├── CurrentUser.java             44  Security-context holder
│   │   │       ├── OnboardingProperties.java     8  Config binding
│   │   │       ├── OnboardingService.java       98  ★ Atomic org bootstrap (FR-1.1):
│   │   │       │                                    org + admin user + wallets +
│   │   │       │                                    default API key in one tx
│   │   │       ├── Organization.java            45  Tenant root
│   │   │       ├── OrganizationRepository.java  11  Data access
│   │   │       ├── PlatformBootstrap.java       54  Platform owner seed on startup
│   │   │       ├── RefreshToken.java            89  Rotating refresh tokens
│   │   │       ├── RefreshTokenRepository.java  24  Data access
│   │   │       ├── Role.java                     9  OWNER / ADMIN / PLATFORM_OWNER
│   │   │       ├── UserAccount.java             72  Users with Argon2id hashes
│   │   │       ├── UserRepository.java          13  Data access
│   │   │       ├── controller/
│   │   │       │   ├── ApiKeysController.java   88  /v1/api_keys CRUD
│   │   │       │   ├── AuthController.java      44  /v1/auth/{login,refresh}
│   │   │       │   └── OrganizationController.java 99 /v1/organizations +
│   │   │       │                                        /v1/organizations/onboard
│   │   │       └── dto/
│   │   │           └── OnboardOrganizationRequest.java 13 Onboarding payload
│   │   └── resources/
│   │       ├── db/migration/
│   │       │   └── V1__payflow_schema.sql      356  ★ 11 tables; immutability
│   │       │                                        triggers (UPDATE/DELETE/TRUNCATE
│   │       │                                        blocked), deferred zero-sum
│   │       │                                        constraint trigger, balance
│   │       │                                        CHECKs, rule-shape CHECKs,
│   │       │                                        FR-4.5 partial unique index for
│   │       │                                        external-leg idempotency
│   │       └── application.yml                     Profiles: local (compose) /
│   │                                                test (Zonky PG) / prod stubs;
│   │                                                batch, outbox, chaos config
│   └── test/java/com/payflow/            1404 LOC · 15 classes
│       ├── architecture/
│       │   └── ArchitectureTest.java                ArchUnit: LedgerPostingService
│       │                                            is the only posting entry point,
│       │                                            layering rules
│       ├── common/
│       │   └── ErrorCodeTest.java                   Error-code table completeness
│       ├── idempotency/
│       │   └── FingerprinterTest.java               Canonical-hash determinism,
│       │                                            key-order insensitivity
│       ├── integration/                             Testcontainers ITs (CI)
│       │   ├── IntegrationTestBase.java             Shared PG16+Redis+Kafka harness
│       │   ├── SplitPaymentFlowIT.java              Story 1: onboard → rules →
│       │   │                                        intent → capture → postings
│       │   ├── IdempotencyHttpIT.java               Story 2: replay, mismatch,
│       │   │                                        concurrent same-key (E4)
│       │   ├── WebhookRetryIT.java                  Story 4: signing, 1s/5s/30s/120s
│       │   │                                        backoff, DLQ, replay
│       │   ├── ReconciliationIT.java                Story 5: drift injection →
│       │   │                                        finding; K8-style run trigger
│       │   └── WithdrawalConcurrencyIT.java         Parallel withdrawal race:
│       │                                            balances never negative
│       ├── ledger/
│       │   └── LedgerPostingServiceTest.java        Zero-sum, external-leg
│       │                                            idempotency, immutable legs
│       ├── outbox/
│       │   ├── SsrfGuardTest.java                   Private-CIDR blocking
│       │   ├── WebhookRetryPolicyTest.java          Backoff schedule math
│       │   └── WebhookSignatureTest.java            HMAC determinism + tamper
│       ├── payment/
│       │   └── SplitCalculatorTest.java             FR-3.4 floor/dust-to-escrow
│       │                                            algebra incl. edge cases
│       └── security/
│           └── JwtServiceTest.java                  RS256 sign/verify/expiry
├── .gitignore                              Target, IDE, secrets exclusion
├── Dockerfile                              Single-stage JRE 21 runtime image
│                                           (expects prebuilt jar in target/)
├── README.md                            98  Quickstart, compose up, curl
│                                           walkthrough of the 5 user stories
├── docker-compose.yml                  2.4K PG16 + Redis 7 + Kafka (KRaft,
│                                           no ZooKeeper) + app
└── pom.xml                             7.9K Java 21, Boot 3.3.5, Bucket4j 8.14
                                            (com.bucket4j), Redisson, Spring
                                            Batch, Flyway, Testcontainers,
                                            ArchUnit, JaCoCo (K9 ≥85% gate)
```

## Module Summary

| Module | Files | LOC | PRD Coverage |
|---|---:|---:|---|
| `common` | 8 | 326 | Error model (RFC 7807), correlation IDs, chaos simulator, JSON helpers |
| `idempotency` | 6 | 586 | FR-4: Idempotency-Key lifecycle, fingerprinting, wallet mutex, optimistic retry |
| `ledger` | 7 | 670 | FR-2: double-entry postings, wallets, withdrawals, single posting path |
| `outbox` | 19 | 1,403 | FR-5: outbox relay → Kafka → signed webhook delivery, retry, DLQ, replay |
| `payment` | 9 | 1,257 | FR-3: payment intent state machine, split rule algebra, snapshots |
| `reconciliation` | 8 | 461 | FR-6: nightly Spring Batch job, findings, run summaries |
| `security` | 10 | 823 | FR-1.4/1.5: JWT + API key auth, distributed rate limiting |
| `tenancy` | 19 | 1,065 | FR-1: org onboarding, users, roles, API keys, platform bootstrap |
| Entry point | 1 | 16 | `PayFlowApplication` |
| **Main total** | **87** | **6,607** | |
| Tests (15 classes) | 15 | 1,404 | 37 unit tests green; 5 Testcontainers ITs for CI |
| Schema migration | 1 | 356 | 11 tables + triggers + invariant CHECKs |
| Docs + scripts + build | — | ~1,385 | HLD, verification, CI, Docker, compose |
| **Grand total** | **115 files** | **~9,750** | |

## Status Snapshot

- `mvn test`: **BUILD SUCCESS — 37/37 unit tests pass** (no Docker required).
- Fresh-database Flyway migration + 18/18 invariant smoke checks: verified.
- `scripts/verify_prd_math.py`: **39/39 checks PASS** (re-confirmed in this tree).
- Testcontainers ITs (`*IT.java`) run under `mvn verify` in CI (Docker required).
- PRD §9 six-point sign-off: **all six PASS** (see `docs/VERIFICATION.md`).
- Out of scope this round: FR-7 React frontend, K1 load-test harness, Grafana dashboards.
