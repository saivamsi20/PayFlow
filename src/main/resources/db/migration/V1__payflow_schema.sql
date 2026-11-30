-- =============================================================================
-- PayFlow — V1__payflow_schema.sql
-- Flyway baseline schema for the PayFlow PRD v1.0 (test mode only).
--
-- Coverage map (FR -> DDL):
--   FR-1.1/1.2/1.3/1.4  organizations, users, refresh_tokens, split_rules, wallets
--   FR-1.6              api_keys (hash + prefix + last4, plaintext never stored)
--   FR-1.5              refresh_tokens (SHA-256 hash, family, status)
--   FR-2.1/2.5          wallets (cached_balance BIGINT, CHECK >= 0, @Version column)
--   FR-2.2/2.3/2.4      ledger_entries + immutability trigger + deferred zero-sum trigger
--   FR-3.1/3.3          payment_intents (split_snapshot JSONB), split_rules (immutable rows)
--   FR-4.5              partial unique backstop indexes (organization_id, idempotency_key, operation)
--   FR-5.1/5.2/5.3/5.8  outbox_events, webhook_endpoints (AES-GCM secret), webhook_delivery_logs
--   FR-6.3/6.4          reconciliation_findings (Spring Batch step output table)
--
-- Money is BIGINT minor units everywhere; INR/USD only; no floating point columns.
-- Spring Batch metadata tables (BATCH_*) are created by Spring Batch itself and
-- are framework infrastructure, not domain entities.
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. Organizations and users (FR-1)
-- -----------------------------------------------------------------------------
CREATE TABLE organizations (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    name                    varchar(120)  NOT NULL,
    parent_organization_id  uuid          REFERENCES organizations(id),
    created_at              timestamptz   NOT NULL DEFAULT now(),
    -- A sub-vendor is an organization whose parent points to its merchant (FR-1.4);
    -- the platform organization has no parent.
    CONSTRAINT organizations_parent_not_self CHECK (parent_organization_id <> id)
);

CREATE INDEX ix_organizations_parent ON organizations (parent_organization_id);

CREATE TABLE users (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid          NOT NULL REFERENCES organizations(id),
    email           varchar(255)  NOT NULL,
    password_hash   varchar(255)  NOT NULL,          -- BCrypt cost 12 (FR-1.3)
    role            varchar(20)   NOT NULL,
    created_at      timestamptz   NOT NULL DEFAULT now(),
    -- Roles are exactly the four personas of PRD 3.1 (checklist point 1).
    CONSTRAINT users_role_check CHECK (role IN
        ('PLATFORM_ADMIN', 'MERCHANT_ADMIN', 'FINANCE_MANAGER', 'DEVELOPER'))
);

-- Email is unique across the whole system, not per tenant (FR-1.3).
CREATE UNIQUE INDEX ux_users_email ON users (lower(email));

-- Hashed refresh-token rows owned by User (FR-1.5) — declared supporting table.
CREATE TABLE refresh_tokens (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid         NOT NULL REFERENCES users(id),
    family_id   uuid         NOT NULL,
    token_hash  char(64)     NOT NULL,               -- SHA-256 hex; plaintext never stored
    status      varchar(10)  NOT NULL DEFAULT 'ACTIVE',
    expires_at  timestamptz  NOT NULL,
    created_at  timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT refresh_tokens_status_check CHECK (status IN ('ACTIVE', 'USED', 'REVOKED'))
);

CREATE UNIQUE INDEX ux_refresh_tokens_hash  ON refresh_tokens (token_hash);
CREATE INDEX        ix_refresh_tokens_family ON refresh_tokens (user_id, family_id);

-- -----------------------------------------------------------------------------
-- 2. API keys (FR-1.6)
-- -----------------------------------------------------------------------------
CREATE TABLE api_keys (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid         NOT NULL REFERENCES organizations(id),
    type            varchar(12)  NOT NULL,
    key_hash        char(64)     NOT NULL,            -- SHA-256 hex of the full key
    key_prefix      varchar(12)  NOT NULL,            -- first 12 chars, e.g. sk_test_9fA2
    last4           varchar(4)   NOT NULL,
    status          varchar(10)  NOT NULL DEFAULT 'ACTIVE',
    expires_at      timestamptz,                      -- set by rotation (FR-1.8)
    last_used_at    timestamptz,                      -- async, <= 1/min (FR-1.9)
    created_at      timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT api_keys_type_check   CHECK (type IN ('PUBLISHABLE', 'SECRET')),
    CONSTRAINT api_keys_status_check CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED'))
);

CREATE UNIQUE INDEX ux_api_keys_hash ON api_keys (key_hash);
CREATE INDEX        ix_api_keys_org  ON api_keys (organization_id, status);

-- -----------------------------------------------------------------------------
-- 3. Wallets (FR-2.1)
-- -----------------------------------------------------------------------------
CREATE TABLE wallets (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid        NOT NULL REFERENCES organizations(id),
    type            varchar(14) NOT NULL,
    currency        char(3)     NOT NULL,
    cached_balance  bigint      NOT NULL DEFAULT 0,
    version         bigint      NOT NULL DEFAULT 0,   -- JPA @Version (FR-2.5, FR-4.7)
    created_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT wallets_type_check     CHECK (type IN ('ESCROW', 'AVAILABLE', 'PLATFORM_FEE')),
    CONSTRAINT wallets_currency_check CHECK (currency IN ('INR', 'USD')),
    -- The final guard against negative balances; must never fire (FR-2.1, E4).
    CONSTRAINT wallets_balance_non_negative CHECK (cached_balance >= 0),
    CONSTRAINT wallets_unique_org_type_ccy  UNIQUE (organization_id, type, currency)
);

-- -----------------------------------------------------------------------------
-- 4. Split rules (FR-3.3) — rows immutable after insert; sets replaced atomically
-- -----------------------------------------------------------------------------
CREATE TABLE split_rules (
    id                         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id            uuid        NOT NULL REFERENCES organizations(id),
    currency                   char(3)     NOT NULL,
    destination_type           varchar(14) NOT NULL,
    destination_wallet_id      uuid        REFERENCES wallets(id),
    sub_vendor_organization_id uuid        REFERENCES organizations(id),
    rule_type                  varchar(10) NOT NULL,
    bps                        integer,
    fixed_amount               bigint,
    active                     boolean     NOT NULL DEFAULT true,
    ordinal                    integer     NOT NULL,
    created_at                 timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT split_rules_destination_check CHECK (destination_type IN
        ('PLATFORM_FEE', 'ESCROW', 'AVAILABLE')),
    CONSTRAINT split_rules_rule_type_check   CHECK (rule_type IN ('PERCENTAGE', 'FIXED')),
    -- PLATFORM_FEE resolves to the platform wallet at capture time (FR-3.3 rule 2);
    -- ESCROW and AVAILABLE name their destination wallet explicitly.
    CONSTRAINT split_rules_dest_wallet CHECK (
        (destination_type =  'PLATFORM_FEE' AND destination_wallet_id IS NULL)
        OR (destination_type <> 'PLATFORM_FEE' AND destination_wallet_id IS NOT NULL)),
    -- Each PERCENTAGE value is 1..10000 bps (FR-3.3 rule 4); each FIXED >= 1 (rule 5).
    CONSTRAINT split_rules_bps CHECK (
        rule_type = 'PERCENTAGE' AND bps BETWEEN 1 AND 10000
        OR rule_type = 'FIXED'   AND bps IS NULL),
    CONSTRAINT split_rules_fixed CHECK (
        rule_type = 'FIXED'      AND fixed_amount >= 1
        OR rule_type = 'PERCENTAGE' AND fixed_amount IS NULL),
    -- AVAILABLE rules target a distinct sub-vendor of the caller (FR-3.3 rule 3).
    CONSTRAINT split_rules_vendor CHECK (
        (destination_type = 'AVAILABLE') = (sub_vendor_organization_id IS NOT NULL)),
    CONSTRAINT split_rules_currency_check CHECK (currency IN ('INR', 'USD'))
);

CREATE INDEX ix_split_rules_active ON split_rules (organization_id, currency, active);

-- -----------------------------------------------------------------------------
-- 5. Payment intents (FR-3) — six-state machine of PRD section 6
-- -----------------------------------------------------------------------------
CREATE TABLE payment_intents (
    id                     uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id        uuid         NOT NULL REFERENCES organizations(id),
    amount                 bigint       NOT NULL,
    currency               char(3)      NOT NULL,
    state                  varchar(12)  NOT NULL,
    merchant_reference     varchar(64),
    split_snapshot         jsonb        NOT NULL,  -- immutable copy of the active set (FR-3.1)
    capture_transaction_id uuid,                   -- set by capture, read by settle/refund
    escrow_amount          bigint,                 -- set by capture, read by settle/refund
    idempotency_key        varchar(64),
    operation              varchar(20)  NOT NULL DEFAULT 'CREATE',
    created_at             timestamptz  NOT NULL DEFAULT now(),
    updated_at             timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT payment_intents_amount_check CHECK (amount BETWEEN 1 AND 10000000000),
    CONSTRAINT payment_intents_currency_check CHECK (currency IN ('INR', 'USD')),
    CONSTRAINT payment_intents_state_check CHECK (state IN
        ('CREATED', 'AUTHORIZED', 'CAPTURED', 'SETTLED', 'REFUNDED', 'FAILED')),
    -- Idempotency-Key format of FR-4.1 (defense in depth; the filter enforces it too).
    CONSTRAINT payment_intents_idem_format CHECK (
        idempotency_key IS NULL OR idempotency_key ~ '^[A-Za-z0-9_-]{16,64}$'),
    -- DB backstop for creation replays when Redis loses a record (FR-4.5).
    CONSTRAINT ux_payment_intents_idem UNIQUE (organization_id, idempotency_key, operation)
);

CREATE INDEX ix_payment_intents_list ON payment_intents (organization_id, state, created_at DESC);

-- -----------------------------------------------------------------------------
-- 6. Ledger entries (FR-2.2 - FR-2.5) — immutable, zero-sum, single posting path
-- -----------------------------------------------------------------------------
CREATE TABLE ledger_entries (
    id                       uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    transaction_id           uuid        NOT NULL,
    organization_id          uuid        NOT NULL REFERENCES organizations(id),
    direction                varchar(6)  NOT NULL,
    amount                   bigint      NOT NULL,
    currency                 char(3)     NOT NULL,
    wallet_id                uuid        REFERENCES wallets(id),
    external_ref             varchar(16),
    payment_intent_id        uuid        REFERENCES payment_intents(id),
    reverses_transaction_id  uuid,                  -- set on refund compensations (FR-3.7)
    idempotency_key          varchar(64),
    operation                varchar(20),
    created_at               timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ledger_entries_direction_check CHECK (direction IN ('DEBIT', 'CREDIT')),
    CONSTRAINT ledger_entries_amount_check    CHECK (amount > 0),
    CONSTRAINT ledger_entries_currency_check  CHECK (currency IN ('INR', 'USD')),
    -- External legs have no wallet and internal legs have no external_ref (PRD 1.3).
    CONSTRAINT ledger_entries_external_leg CHECK (
        (wallet_id IS NULL) = (external_ref IS NOT NULL)),
    CONSTRAINT ledger_entries_external_values CHECK (external_ref IN
        ('EXTERNAL_PAYER', 'EXTERNAL_PAYOUT')),
    CONSTRAINT ledger_entries_idem_format CHECK (
        idempotency_key IS NULL OR idempotency_key ~ '^[A-Za-z0-9_-]{16,64}$'),
    CONSTRAINT ledger_entries_operation_check CHECK (operation IN
        ('CAPTURE', 'SETTLE', 'REFUND', 'WITHDRAWAL'))
);

CREATE INDEX ix_ledger_by_transaction ON ledger_entries (transaction_id);
CREATE INDEX ix_ledger_by_wallet      ON ledger_entries (wallet_id, created_at DESC);
CREATE INDEX ix_ledger_by_intent      ON ledger_entries (organization_id, payment_intent_id);

-- FR-4.5 backstop: one external payer/payout leg per (org, key, operation).
-- Capture/refund stamp EXTERNAL_PAYER; withdrawal stamps EXTERNAL_PAYOUT.
CREATE UNIQUE INDEX ux_ledger_idem_payer ON ledger_entries (organization_id, idempotency_key, operation)
    WHERE external_ref = 'EXTERNAL_PAYER' AND idempotency_key IS NOT NULL;
CREATE UNIQUE INDEX ux_ledger_idem_payout ON ledger_entries (organization_id, idempotency_key, operation)
    WHERE external_ref = 'EXTERNAL_PAYOUT' AND idempotency_key IS NOT NULL;

-- FR-2.3: ledger rows are immutable for every role, including the table owner.
CREATE OR REPLACE FUNCTION payflow_ledger_is_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries are immutable (FR-2.3): % is prohibited', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_immutable
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION payflow_ledger_is_immutable();

CREATE TRIGGER trg_ledger_no_truncate
    BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION payflow_ledger_is_immutable();

-- FR-2.4: deferred constraint trigger re-checks the whole transaction_id group
-- at COMMIT (all rows of the posting are visible by then).
CREATE OR REPLACE FUNCTION payflow_assert_transaction_zero_sum() RETURNS trigger AS $$
BEGIN
    IF (SELECT COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE -amount END), 0)
        FROM ledger_entries WHERE transaction_id = NEW.transaction_id) <> 0 THEN
        RAISE EXCEPTION 'ledger transaction % is not balanced (FR-2.4)', NEW.transaction_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_ledger_zero_sum
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION payflow_assert_transaction_zero_sum();

-- -----------------------------------------------------------------------------
-- 7. Outbox events (FR-5.3) — written in the same transaction as the transition
-- -----------------------------------------------------------------------------
CREATE TABLE outbox_events (
    id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_id   uuid        NOT NULL,
    event_type     varchar(32) NOT NULL,
    payload        jsonb       NOT NULL,
    correlation_id varchar(64),
    status         varchar(10) NOT NULL DEFAULT 'PENDING',
    created_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT outbox_events_type_check CHECK (event_type IN
        ('payment_intent.created', 'payment_intent.authorized', 'payment_intent.captured',
         'payment_intent.settled', 'payment_intent.refunded', 'payment_intent.failed',
         'wallet.withdrawal.completed')),
    CONSTRAINT outbox_events_status_check CHECK (status IN ('PENDING', 'PUBLISHED'))
);

CREATE INDEX ix_outbox_pending   ON outbox_events (status, created_at) WHERE status = 'PENDING';
CREATE INDEX ix_outbox_aggregate ON outbox_events (aggregate_id, created_at);

-- -----------------------------------------------------------------------------
-- 8. Webhook endpoints and delivery logs (FR-5.1, FR-5.8)
-- -----------------------------------------------------------------------------
CREATE TABLE webhook_endpoints (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id  uuid        NOT NULL REFERENCES organizations(id),
    url              text        NOT NULL,
    event_types      jsonb       NOT NULL,   -- array of catalog values or ["*"]
    status           varchar(10) NOT NULL DEFAULT 'ACTIVE',
    secret_encrypted bytea       NOT NULL,   -- AES-256-GCM; plaintext shown once (FR-5.1)
    chaos_mode       varchar(8)  NOT NULL DEFAULT 'NONE',
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT webhook_endpoints_status_check CHECK (status IN ('ACTIVE', 'DISABLED')),
    CONSTRAINT webhook_endpoints_chaos_check  CHECK (chaos_mode IN ('NONE', 'FAIL_500')),
    -- Dev profile allows http on localhost; every other URL must be https (FR-5.1).
    CONSTRAINT webhook_endpoints_https CHECK (
        url ~ '^https://'
        OR url ~ '^http://(localhost|127\.0\.0\.1)(:\d+)?(/.*)?$')
);

CREATE INDEX ix_webhook_endpoints_org ON webhook_endpoints (organization_id, status);

CREATE TABLE webhook_delivery_logs (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id         uuid        NOT NULL,
    endpoint_id      uuid        NOT NULL REFERENCES webhook_endpoints(id),
    organization_id  uuid        NOT NULL REFERENCES organizations(id),
    attempt_number   integer     NOT NULL,
    status           varchar(16) NOT NULL,
    http_status      integer,
    error            varchar(16),
    duration_ms      integer,
    next_attempt_at  timestamptz,
    replayed_from_id uuid        REFERENCES webhook_delivery_logs(id),
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT delivery_logs_status_check CHECK (status IN
        ('SUCCEEDED', 'RETRY_SCHEDULED', 'DEAD_LETTERED')),
    CONSTRAINT delivery_logs_error_check CHECK (error IN
        ('TIMEOUT', 'CONNECTION_ERROR', 'HTTP_5XX', 'HTTP_4XX', 'REDIRECT', 'SIMULATED_500')),
    CONSTRAINT delivery_logs_attempt_check CHECK (attempt_number >= 1)
);

CREATE INDEX ix_delivery_logs_event    ON webhook_delivery_logs (event_id);
CREATE INDEX ix_delivery_logs_endpoint ON webhook_delivery_logs (endpoint_id, created_at DESC);
CREATE INDEX ix_delivery_logs_org      ON webhook_delivery_logs (organization_id, created_at DESC);

-- -----------------------------------------------------------------------------
-- 9. Reconciliation findings (FR-6.3/6.4) — Spring Batch step output table
--    Run summaries live in Spring Batch JOB_EXECUTION metadata (no domain table).
-- -----------------------------------------------------------------------------
CREATE TABLE reconciliation_findings (
    id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id         bigint      NOT NULL,   -- Spring Batch JobExecution id
    finding_type   varchar(24) NOT NULL,
    wallet_id      uuid,
    transaction_id uuid,
    expected       bigint,
    actual         bigint,
    delta          bigint,
    created_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT reconciliation_findings_type_check CHECK (finding_type IN
        ('BALANCE_MISMATCH', 'NEGATIVE_BALANCE', 'UNBALANCED_TRANSACTION')),
    CONSTRAINT reconciliation_findings_target CHECK (
        (finding_type = 'UNBALANCED_TRANSACTION' AND transaction_id IS NOT NULL)
        OR (finding_type <> 'UNBALANCED_TRANSACTION' AND wallet_id IS NOT NULL))
);

CREATE INDEX ix_reconciliation_run ON reconciliation_findings (run_id);
CREATE INDEX ix_reconciliation_wallet ON reconciliation_findings (wallet_id);

-- -----------------------------------------------------------------------------
-- 10. Application role privileges (FR-2.3)
--     Flyway runs as the migration/owner role; the application connects as
--     payflow_app, which gets NO UPDATE/DELETE on ledger_entries.
-- -----------------------------------------------------------------------------
DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'payflow_app') THEN
        CREATE ROLE payflow_app NOLOGIN;
    END IF;
END
$$;

GRANT USAGE ON SCHEMA public TO payflow_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO payflow_app;
-- The immutable ledger: INSERT + SELECT only for the application role.
REVOKE UPDATE, DELETE ON ledger_entries FROM payflow_app;
REVOKE TRUNCATE ON ledger_entries FROM payflow_app;
