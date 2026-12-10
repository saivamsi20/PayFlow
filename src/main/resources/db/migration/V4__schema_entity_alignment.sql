-- V4: align the physical schema with the JPA entities (hibernate.ddl-auto=validate).
-- Two drift classes exist between V1 as originally executed and the entities:
--   1. CHAR(n) hash/currency columns vs @Column(length=n) varchar expectations
--      (refresh_tokens.token_hash, api_keys.key_hash, currency char(3) columns);
--   2. outbox_events.published_at (FR-5.4) and the extended webhook_delivery_logs
--      chain shape (event_id as the evt_+UUID payload key, event_type, chain_id,
--      request_headers - LLD D5) introduced with the outbox hardening work.
-- Additive-only migration so Flyway checksums of V1..V3 remain valid.

-- 1. CHAR(n) -> varchar(n): Hibernate expects Types#VARCHAR for String fields
ALTER TABLE refresh_tokens  ALTER COLUMN token_hash TYPE varchar(64);
ALTER TABLE api_keys        ALTER COLUMN key_hash   TYPE varchar(64);
ALTER TABLE wallets         ALTER COLUMN currency   TYPE varchar(3);
ALTER TABLE split_rules     ALTER COLUMN currency   TYPE varchar(3);
ALTER TABLE payment_intents ALTER COLUMN currency   TYPE varchar(3);
ALTER TABLE ledger_entries  ALTER COLUMN currency   TYPE varchar(3);

-- 2. outbox_events.published_at: set by the relay after the broker ack (FR-5.4)
ALTER TABLE outbox_events ADD COLUMN IF NOT EXISTS published_at timestamptz;

-- 3. webhook_delivery_logs extended chain shape (LLD D5)
-- event_id: uuid -> varchar(64) (evt_ + UUID, the id inside the outbox payload)
ALTER TABLE webhook_delivery_logs
    ALTER COLUMN event_id TYPE varchar(64) USING event_id::text;
ALTER TABLE webhook_delivery_logs
    ADD COLUMN IF NOT EXISTS event_type varchar(32) NOT NULL DEFAULT 'UNKNOWN';
ALTER TABLE webhook_delivery_logs ALTER COLUMN event_type DROP DEFAULT;
ALTER TABLE webhook_delivery_logs
    ADD COLUMN IF NOT EXISTS chain_id uuid NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE webhook_delivery_logs ALTER COLUMN chain_id DROP DEFAULT;
ALTER TABLE webhook_delivery_logs
    ADD COLUMN IF NOT EXISTS request_headers jsonb;
CREATE INDEX IF NOT EXISTS ix_delivery_logs_chain
    ON webhook_delivery_logs (chain_id, attempt_number);
