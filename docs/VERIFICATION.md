# PayFlow PRD — Pre-Implementation Verification Report

| Field | Value |
|---|---|
| Document under review | PayFlow Product Requirements Document v1.0, dated 2026-11-23, "Approved for Engineering" |
| Checklist verified | PRD Section 9, points 1–6 |
| Verdict | **ALL SIX POINTS: PASS — cleared to write the HLD and SQL schema** |
| Method | Manual cross-reference of every FR, story, matrix row and edge case against the checklist rules, plus a machine-checked arithmetic re-derivation (`scripts/verify_prd_math.py`, 39/39 checks pass, including a 20,000-case randomized property test of the FR-3.4 split algorithm) |
| Reviewer | PayFlow engineering verification, 2026-11-30 |

---

## Summary of Findings

| # | Checklist point | Verdict | Evidence highlights |
|---|---|---|---|
| 1 | Entity and enum consistency | **PASS** | 10 entities only; 4 roles; 3 wallet types; all 7 declared supporting attributes/tables located in the FRs |
| 2 | State machine consistency | **PASS** | 6 states, 7 legal transitions; matrix rows match FR-3.1–FR-3.7 and Stories 2–4 exactly |
| 3 | Financial invariants | **PASS** | All stated examples re-derived by script; zero-sum proven for all 4 money flows; escrow leg always ≥ 1 |
| 4 | Idempotency and concurrency coverage | **PASS** | 6 protected endpoints; status codes match FR-4.3/4.4 vs Stories 1–6 and E1–E3, E15; 10 s lease > 5 s tx timeout holds everywhere |
| 5 | RBAC and scope alignment | **PASS** | All 12 matrix rows traceable to FRs; cross-tenant = 404; key-scope violations = 403; every denial testable |
| 6 | Error and event catalog alignment | **PASS** | All 20 codes in 7.6 are used and all used codes exist in 7.6; 7 events map 1:1 to transitions/withdrawal; retry timings agree to the second |

Six non-blocking observations were recorded; none require a PRD change before the HLD. See "Observations" at the end.

---

## Point 1 — Entity and Enum Consistency: PASS

**Rule:** Only `Organization`, `User`, `ApiKey`, `Wallet`, `PaymentIntent`, `SplitRule`, `LedgerEntry`, `OutboxEvent`, `WebhookEndpoint`, `WebhookDeliveryLog` may appear; roles and wallet types are the fixed four/three enums; supporting attributes and tables must be declared and introduce no new entity.

**Entities.** Every data-touching sentence in the PRD was mapped to one of the ten entities. `payment_intents` creation (FR-3.1), capture/settle/refund (FR-3.5–3.7), split rules (FR-3.3), wallets and ledger (FR-2.x), outbox (FR-5.3), endpoints (FR-5.1), delivery logs (FR-5.8) — all covered. The two data stores that could look like hidden entities are explicitly declared: hashed refresh-token rows "owned by `User`" (FR-1.5, declared in the checklist) and the Spring Batch output table `reconciliation_findings` (FR-6.4, declared as infrastructure). Idempotency state lives in Redis (FR-4.2) with a DB *backstop expressed as unique constraints* (FR-4.5), not as an entity. PaymentIntent state history (FR-3.8) is derivable from `OutboxEvent` rows (`aggregate_id`, `event_type`, `created_at`) and from `LedgerEntry.payment_intent_id`, so no `StateTransition` entity is needed.

**Enums.** Roles `PLATFORM_ADMIN`, `MERCHANT_ADMIN`, `FINANCE_MANAGER`, `DEVELOPER` appear identically in 3.1, 3.2, FR-1.2 and FR-1.3; no other role string occurs anywhere. Wallet types `ESCROW`, `AVAILABLE`, `PLATFORM_FEE` cover FR-1.1 (merchant wallets), FR-1.2 (platform wallet), FR-2.7 (withdrawal from `AVAILABLE` only), FR-3.5 (credit legs), FR-3.6 (escrow release) and FR-7.3/7.5 (dashboard groupings).

**Supporting attributes.** All seven declared items are located and used as column values, not entities:

| Declared item | Where the PRD uses it |
|---|---|
| `parent_organization_id` | FR-1.4 sub-vendor creation; FR-3.3 rule 3 (vendor eligibility) |
| `external_ref` | §1.3 conventions; FR-2.7 `EXTERNAL_PAYOUT`; FR-3.5/3.7 `EXTERNAL_PAYER` |
| `chaos_mode` | FR-5.1 endpoint column; FR-7.7 toolbar toggle |
| `reverses_transaction_id` | FR-3.7 refund compensating transaction; Story 4 |
| `replayed_from_id` | FR-5.8 log column; FR-5.9 manual replay |
| hashed refresh-token rows | FR-1.5 rotation, family revocation |
| `reconciliation_findings` | FR-6.3/6.4 batch output |

Wallet uniqueness `(organization_id, type, currency)` (FR-2.1) is consistent with FR-1.1's four wallets per merchant and FR-1.2's two platform wallets — no combination collides.

---

## Point 2 — State Machine Consistency: PASS

**Rule:** Exactly six states; every transition in Section 6 matches FR-3.2–FR-3.7 and Stories 2–4; no transition exists outside the matrix.

Enumerated transitions and their single definition sites:

| Transition | Defined in | Confirmed by |
|---|---|---|
| (none) → `CREATED` | FR-3.1 | Matrix row 1; Story 1 (201, state `CREATED`) |
| `CREATED` → `AUTHORIZED` | FR-3.2 (`pm_test_approve`) | Matrix row 2 |
| `CREATED` → `FAILED` | FR-3.2 (`pm_test_decline`, 402 `PAYMENT_DECLINED`) | Matrix row 3; event `payment_intent.failed` in FR-5.2 |
| `AUTHORIZED` → `CAPTURED` | FR-3.5 | Matrix row 4; Story 2 (4 ledger entries) |
| `CAPTURED` → `SETTLED` | FR-3.6 | Matrix row 5; Story 3; G5 |
| `CAPTURED` → `REFUNDED` | FR-3.7 (allowed from `CAPTURED` and `SETTLED`) | Matrix row 6; Story 4 |
| `SETTLED` → `REFUNDED` | FR-3.7 | Matrix row 7; Story 4 scenario 2 |

`REFUNDED` and `FAILED` are terminal in the matrix and in FR-3.7 ("Any action → 409"). Negative paths cross-check: capture from `CREATED` (Story 2 scenario 2, E10), settle from `AUTHORIZED` (Story 3 scenario 2), refund from `AUTHORIZED` and second refund from `REFUNDED` (Story 4 scenarios 3–4) all yield `409 INVALID_STATE_TRANSITION` with zero ledger rows, matching the matrix's invalid-transition column. The PRD's declared split math (escrow leg = remainder, percentages summing to 10,000 bps) guarantees the capture transaction is always postable, so no hidden state is required. **No transition exists outside the matrix.**

---

## Point 3 — Financial Invariants: PASS (machine-verified)

**Rule:** Each money flow posts a balanced transaction through `LedgerPostingService`; `BIGINT` minor units; `INR`/`USD` only; no floats; the worked examples check out.

`scripts/verify_prd_math.py` re-derives every stated number with pure integer arithmetic and a 20,000-case property test. Results (abridged; full output in the script log):

| Check | Script result |
|---|---|
| FR-1.1 default set `200 + 9800 = 10000 bps` | PASS |
| Story data set `200 + 1000 + 8800 = 10000 bps` | PASS |
| FR-3.4 example: `100000 → fee 2000, vendor 10000, escrow 88000` | PASS |
| FR-3.4 rounding: `10001 → 200, 1000, 8801` (dust to escrow) | PASS |
| Story 2 capture: exactly 4 entries, zero-sum, balances `2000/10000/88000` | PASS |
| Story 3 settle: escrow 88000 → 0, available 0 → 88000, others untouched | PASS |
| Story 4 refund before settle: debits `2000+10000+88000` vs credit `100000`, zero-sum; wallets back to 0 | PASS |
| Story 4 refund after settle: merchant share debits `AVAILABLE` | PASS |
| Story 4 / E11: after 50000 withdrawal available = 38000, shortfall = 50000, nothing written | PASS |
| E4: 1000 balance, two parallel 800s → one 200, final balance 200 | PASS |
| Property test (20,000 random valid sets, amounts up to 10^10): zero-sum always holds, escrow leg always ≥ 1, zero-amount fee/vendor legs dropped safely | PASS (0 violations) |
| Retry schedule T+0, 1m, 6m, 36m, 156m; chaos schedule 0/1/5/30/120 s; 24 h = 86,400 s; 10^10 fits `BIGINT` | PASS |

**Zero-sum structural argument (independent of examples).** Capture posts `DEBIT EXTERNAL_PAYER amount` plus credit legs where non-escrow percentage legs are `floor(R·bps/10000)` and the `ESCROW` leg is `R − Σ(non-escrow floors)`. Since all percentage rules sum to exactly 10,000 bps (FR-3.3 rule 4) and `ESCROW` bps ≥ 1, the sum of non-escrow floors is ≤ `floor(9999·R/10000) ≤ R − 1`, so the escrow leg is ≥ 1 and the credit legs sum to exactly the debited amount. Settlement and withdrawal are two-leg mirror transfers. Refund posts one `DEBIT` per original credit leg plus one `CREDIT EXTERNAL_PAYER` equal to their sum. Every flow therefore satisfies `ΣCREDIT − ΣDEBIT = 0` at the service layer (FR-2.2), the deferred trigger (FR-2.4) and reconciliation (FR-6.2) — the three layers K2 requires.

**No floats.** §1.3 mandates integer minor units; FR-2.1 stores `cached_balance BIGINT`; 7.1 adds an ArchUnit/Checkstyle build breaker on `float`/`double`/`Float`/`Double`; FR-7.2 forbids floating-point math in the frontend. Currency is constrained to `INR`/`USD` in §1.3, FR-2.7 and E16.

---

## Point 4 — Idempotency and Concurrency Coverage: PASS

**Protected endpoints.** The six endpoints of FR-4.1 (create, authorize, capture, settle, refund, withdrawal) match the matrix preamble ("Every transition below requires Idempotency-Key"), Stories 1–4 (each scenario supplies a key), FR-2.7 (withdrawal) and the toolbar flows in FR-7.7 (shared key across duplicate clicks). The deliberate exception — webhook replay needs no key (FR-5.9) — is justified in-text ("moves no money; receivers deduplicate on event id") and touches no ledger row.

**Status codes.**

| Behavior | FR-4.3/4.4 | Story/E-row evidence | Match |
|---|---|---|---|
| Same key + same fingerprint, completed → cached response, `Idempotent-Replayed: true` | FR-4.3 | Story 1 scenario 2; Story 3 scenario 4; Story 6 timeout retry; E1 | ✓ |
| Same key while `IN_PROGRESS` → `409 IDEMPOTENCY_IN_PROGRESS`, `Retry-After: 1` | FR-4.3 | Story 1 scenario 4; E3; toolbar retries 409s 1×/s up to 5× (FR-7.7) | ✓ |
| Same key, different fingerprint → `422 IDEMPOTENCY_KEY_REUSED` | FR-4.3 | Story 1 scenario 3; E2 | ✓ |
| Cache `2xx/402/409 STATE/422`; drop on `429/5xx/WALLET_BUSY/CONCURRENT_MODIFICATION` | FR-4.4 | E18 ("response not cached"); E12/E13 keys released for retry | ✓ |
| Missing/malformed key → `400 IDEMPOTENCY_KEY_REQUIRED` | FR-4.1 | Story 1 scenario 5 (no row created) | ✓ |
| Redis TTLs: `IN_PROGRESS` 30 s, `COMPLETED` 86,400 s | FR-4.2 | Story 1 ("TTL of at most 86400 seconds"); E14 ("marker expires in 30 s") | ✓ |

**Concurrency numbers agree everywhere.** Lock order ascending `wallet_id`, wait 2 s, lease 10 s (FR-4.6 = 7.2 = E12); optimistic retries 3× at 25/50/100 ms ± 20 % jitter (FR-4.7 = E13); transaction timeout 5 s < 10 s lease (FR-4.8 = 7.2), so a lock cannot outlive its transaction; Redis outage fails closed with `503 DEPENDENCY_UNAVAILABLE` (FR-4.10 = E15 = 7.3 fallback); K2/K3/K4 targets restate the same test conditions (10,000 duplicates → 1 state change; 1,000 concurrent withdrawals → 0 negative balances; E4 is the two-request minimum case). The DB backstop tuple `(organization_id, idempotency_key, operation)` (FR-4.5) is implementable with partial unique indexes on the external legs of `ledger_entries` plus the uniqueness on `payment_intents` creation — see HLD §4.4 for the exact mechanism.

---

## Point 5 — RBAC and Scope Alignment: PASS

Every matrix row in 3.2 traces to the FR that defines the capability, and the special rules beneath the matrix are consistent:

| Matrix row | Defining FR / rule | Consistency notes |
|---|---|---|
| API keys: MA ✓, DEV ✓, FM ✗, PA ✗ | FR-1.6–1.9 | Key management requires a user JWT (FR-1.7) — consistent |
| Payment capture: MA/FM/DEV ✓, PA ✗ | FR-3.5; key scope FR-1.7 | `pk_` create/authorize/read; `sk_` additionally capture/settle/refund — matches "also create and authorize" row intent |
| Split rules: MA/FM/PA ✓, DEV ✗ | FR-3.3; rule "PA may write split rule sets for any Organization" | PA write scope explicitly granted, reads across tenants (3.1) |
| Escrow release: MA/FM ✓, DEV/PA ✗ | FR-3.6 | Story 3 scenario 3 asserts DEV → `403 FORBIDDEN` |
| Ledger viewing: MA/FM/PA ✓, DEV ✗ | FR-2.6 | FR-7.3 hides balances/ledger from DEV — consistent |
| Webhooks: MA/DEV ✓, FM/PA ✗ | FR-5.1, FR-5.9 | Replay limited to MA/DEV in FR-5.9 — matches matrix |
| Reconciliation: MA/FM/PA ✓, DEV ✗ | FR-6.5 | Org roles see own findings; PA sees all |
| Refund: MA/FM ✓, DEV/PA ✗ | FR-3.7 | — |
| Withdrawal: MA/FM ✓, DEV/PA ✗ | FR-2.7 | — |
| Chaos toolbar: MA/DEV ✓, FM/PA ✗ | FR-7.7/7.8 | Toolbar renders only for MA/DEV |
| User invitation: MA only | FR-1.3 | Email unique system-wide; BCrypt cost 12 |

Cross-tenant access returns `404 NOT_FOUND`, never 403 (matrix rule, FR-1.10, E20) — the repository filter makes foreign resources indistinguishable from missing ones, which is the safer disclosure posture. Out-of-scope API-key calls return `403 FORBIDDEN` (FR-1.7). Dashboard analytics visible to all roles with DEVELOPER's restricted projection (3.2 rule 4, FR-7.3) is internally consistent. Every "Denied" cell is mechanically testable, satisfying the 7.4 requirement that each denial has an automated test.

---

## Point 6 — Error and Event Catalog Alignment: PASS

**Error codes.** The 7.6 catalog has 20 codes. Cross-referencing every error mention in Sections 4–8:

- Every code in 7.6 is used: `VALIDATION_FAILED` (FR-3.2), `IDEMPOTENCY_KEY_REQUIRED` (FR-4.1, Story 1), `UNAUTHENTICATED` (FR-1.9, E19), `REFRESH_TOKEN_REUSED` (FR-1.5), `PAYMENT_DECLINED` (FR-3.2, matrix row 3), `FORBIDDEN` (FR-1.7, Story 3), `CHAOS_DISABLED` (FR-7.8, Story 6), `NOT_FOUND` (FR-1.10, E20), `INVALID_STATE_TRANSITION` (FR-3.5–3.7, matrix, E10), `IDEMPOTENCY_IN_PROGRESS` (FR-4.3, E3), `WALLET_BUSY` (FR-4.6, E12), `CONCURRENT_MODIFICATION` (FR-4.7, E13), `EMAIL_ALREADY_REGISTERED` (FR-1.1), `IDEMPOTENCY_KEY_REUSED` (FR-4.3, E2), `INSUFFICIENT_BALANCE` (FR-2.7, FR-3.7, E4, E11), `SPLIT_RULES_INVALID` (FR-3.3, E5), `SPLIT_FIXED_EXCEEDS_AMOUNT` (FR-3.1, matrix row 1), `CURRENCY_MISMATCH` (FR-2.7, E16), `RATE_LIMITED` (7.3, E18), `DEPENDENCY_UNAVAILABLE` (FR-4.10, E15).
- Every error mention in Sections 4–8 resolves to exactly one catalog entry with one HTTP status; no ad-hoc code appears (searched: 400/401/402/403/404/409/422/429/503 usages all carry a catalog code). RFC 7807 shape with `code`/`correlationId` extensions is specified once (7.6) and assumed consistently.

**Events.** FR-5.2 lists exactly seven types. Each maps to exactly one producer: `payment_intent.created` (FR-3.1), `.authorized` and `.failed` (FR-3.2), `.captured` (FR-3.5), `.settled` (FR-3.6), `.refunded` (FR-3.7), `wallet.withdrawal.completed` (FR-2.7). Section 6's preamble ("emits one OutboxEvent in the same transaction") and FR-3.9/FR-5.3 make the emission atomic with the transition; declined authorizations commit `payment_intent.failed`, which is in the catalog.

**Retry timings.** FR-5.7: 5 attempts, waits 1m/5m/30m/2h, cumulative `T+0, T+1m, T+6m, T+36m, T+156m` — identical to Story 5 scenario 3, rows E6/E7, and G7. K7's ±10 s tolerance matches Story 5's "each within 10 seconds". The 5-second delivery timeout appears in FR-5.5, Story 5 scenario 4 and E6 identically. Chaos division by 60 yields 1/5/30/120 s waits and "about 156 seconds" total (FR-7.7, Story 6) — script-verified. DLQ topic `payflow.webhooks.dlq` and the `SIMULATED_500` error value appear in FR-5.8 and FR-7.7 consistently. The signature format `t=<unix>,v1=<64 hex>` (FR-5.6) matches Story 5 scenario 1 byte-for-byte.

---

## Observations (non-blocking; carried into the HLD as design notes)

1. **Split snapshot representation.** FR-3.1 says the active rule set is snapshotted "into immutable references on the intent". Since `SplitRule` rows are immutable after insert (FR-3.3) and rule sets are replaced by deactivation, the HLD stores the snapshot as a `JSONB` column on `payment_intents` plus the active rule ids — no new entity, and the refund path can reconstruct per-leg destinations without re-reading mutable rules.
2. **DB backstop mechanics.** FR-4.5's tuple `(organization_id, idempotency_key, operation)` is enforced on `ledger_entries` via *partial* unique indexes over the single external leg of each transaction (`EXTERNAL_PAYER` for capture/refund, `EXTERNAL_PAYOUT` for withdrawal); settlement needs no ledger backstop because `CAPTURED → SETTLED` is one-shot by the state machine and its legs are internal transfers. The HLD documents this mapping.
3. **`ledger_entries.organization_id` for external legs.** Tenant filtering (FR-1.10) needs `organization_id` on every row; for `wallet_id IS NULL` external legs the HLD defines it as the acting organization (the intent's organization or the withdrawing wallet's owner), so ledger views and reconciliation scope correctly.
4. **Reconciliation run summary.** FR-6.4's run fields (`started_at`, `wallets_checked`, …) map onto Spring Batch's `JOB_EXECUTION` metadata rather than a new domain table, keeping checklist point 1's "no new entity" promise; `reconciliation_findings` remains the step-output table.
5. **Matrix row numbering.** The note "Rows 8 to 11 are added because FR-2, FR-3, FR-7, and FR-1 define those actions" resolves correctly: row 8 (refund) ← FR-3.7, row 9 (withdrawal) ← FR-2.7, row 10 (chaos toolbar) ← FR-7.7, row 11 (user invitation) ← FR-1.3.
6. **Same key across different operations.** Because the FR-4.2 fingerprint includes the HTTP path, re-using one key across two different endpoints yields `422 IDEMPOTENCY_KEY_REUSED` before the DB backstop's `operation` component ever matters. The `operation` column is therefore defensive depth, and the docs steer clients to one key per logical operation.

---

## Sign-off

| Point | Statement | Verdict |
|---|---|---|
| 1 | Entity and enum consistency | **PASS** |
| 2 | State machine consistency | **PASS** |
| 3 | Financial invariants (arithmetic machine-checked) | **PASS** |
| 4 | Idempotency and concurrency coverage | **PASS** |
| 5 | RBAC and scope alignment | **PASS** |
| 6 | Error and event catalog alignment | **PASS** |

**Cleared to proceed** with the High-Level Design and the PostgreSQL schema (`V1__payflow_schema.sql`). The six observations above are incorporated as binding design notes in the HLD; they refine implementation details without altering any PRD requirement.
