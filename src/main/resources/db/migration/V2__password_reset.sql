-- FR-1.6 password reset (self-service): every reset request carries
-- (a) a 256-bit email-link token, stored only as a SHA-256 hash, and
-- (b) a 6-digit OTP, stored only as a BCrypt hash.
-- Setting a new password requires BOTH: the link token and the OTP.
-- One live request per user; new requests supersede older ones.
CREATE TABLE password_reset_requests (
    id              uuid PRIMARY KEY,
    user_id         uuid         NOT NULL REFERENCES users(id),
    token_hash      varchar(64)  NOT NULL,             -- SHA-256 hex of the link token
    otp_hash        varchar(255) NOT NULL,             -- BCrypt of the 6-digit OTP
    otp_attempts    integer      NOT NULL DEFAULT 0,   -- wrong-code counter (lockout at 5)
    otp_verified    boolean      NOT NULL DEFAULT false,
    used            boolean      NOT NULL DEFAULT false,
    created_at      timestamptz  NOT NULL DEFAULT now(),
    expires_at      timestamptz  NOT NULL,             -- link token TTL (30 min)
    otp_expires_at  timestamptz  NOT NULL,             -- OTP TTL (10 min)
    used_at         timestamptz
);

CREATE UNIQUE INDEX ux_password_reset_token_hash ON password_reset_requests (token_hash);
CREATE INDEX ix_password_reset_user ON password_reset_requests (user_id, created_at DESC);
