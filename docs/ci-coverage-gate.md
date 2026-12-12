# CI coverage gate: how the controller gaps were closed

The K9 gate (`.github/workflows/ci.yml`) enforces, per Java package,
`jacoco-maven-plugin:0.8.12:check` with `LINE COVEREDRATIO >= 0.85` on
`com.payflow.ledger.*`, `com.payflow.payment.*`, `com.payflow.idempotency.*`
and `com.payflow.outbox.*`.

Run #11 (2026-12-12) reported exactly two violations:

| Package | Before | After (unit tests only) |
| --- | --- | --- |
| `com.payflow.outbox.controller` | 0.06 | 1.00 |
| `com.payflow.payment.controller` | 0.29 | 1.00 |

## What was added

Pure-Mockito unit tests (no Spring context), one suite per controller:

- `com.payflow.outbox.controller.WebhookEndpointsControllerTest` -- FR-5.1:
  the webhook secret is returned exactly once (on create), never reflected
  by list/update; `status` / `chaos_mode` enum validation; event_types JSON
  tolerance.
- `com.payflow.outbox.controller.WebhookDeliveriesControllerTest` -- FR-5.9 /
  FR-7.6: filter parsing, limit clamping (1..200), keyset cursor building,
  header/payload redaction paths and the manual replay envelope published to
  `payflow.webhooks.replay` with attempt 1 and a fresh chain id.
- `com.payflow.payment.controller.SplitRulesControllerTest` -- FR-3.3:
  destination wallet resolution (explicit / PLATFORM_FEE / null),
  percentage-vs-fixed value reporting, PLATFORM_ADMIN cross-org reads and
  the missing-platform-wallet fallback.
- `com.payflow.payment.controller.PaymentIntentControllerTest` -- FR-3 /
  FR-4.1: Idempotency-Key forwarding on create/authorize/capture/settle/
  refund, ledger visibility per the PRD 3.2 matrix, state filter parsing and
  cursor pagination.

## Local verification

`mvn test` plus `org.jacoco:jacoco-maven-plugin:0.8.12:report` on the same
commit: 123 unit tests, 0 failures, both controller packages at 100% line
coverage (202/202 executable lines).
