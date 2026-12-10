-- organizations.kind (FR-1.1 / FR-1.3): the JPA entity carries an
-- EnumType.STRING `kind` field, but V1 as originally executed does not
-- create the column, and the app runs with hibernate.ddl-auto=validate.
-- Adding a NEW migration (instead of editing V1) keeps the Flyway
-- checksums of databases that already ran V1/V2 valid.
ALTER TABLE organizations ADD COLUMN IF NOT EXISTS kind varchar(12) NOT NULL DEFAULT 'MERCHANT';

-- An existing database created its platform org before this column
-- existed (bootstrap is idempotent and will not re-run); relabel it.
UPDATE organizations SET kind = 'PLATFORM'
 WHERE name = 'PayFlow Platform' AND parent_organization_id IS NULL;

CREATE INDEX IF NOT EXISTS ix_organizations_kind ON organizations (kind);

ALTER TABLE organizations DROP CONSTRAINT IF EXISTS organizations_kind_check;
ALTER TABLE organizations ADD CONSTRAINT organizations_kind_check
    CHECK (kind IN ('PLATFORM', 'MERCHANT', 'SUB_VENDOR'));
