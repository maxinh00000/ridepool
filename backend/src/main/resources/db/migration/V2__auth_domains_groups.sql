-- Milestone 1: email OTP sign-in, refresh tokens, globally unique tenant domains, group windows.

-- ---------------------------------------------------------------- tenant domains
-- One row per email domain. The primary key makes a domain belong to at most one tenant,
-- which is what lets sign-in pick the tenant from the email address alone.
CREATE TABLE tenant_domains (
    domain      text PRIMARY KEY CHECK (domain = lower(domain)),
    tenant_id   uuid NOT NULL REFERENCES tenants(id),
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_tenant_domains_tenant ON tenant_domains (tenant_id);

INSERT INTO tenant_domains (domain, tenant_id)
SELECT DISTINCT lower(d), t.id FROM tenants t, unnest(t.allowed_domains) AS d
ON CONFLICT (domain) DO NOTHING;

ALTER TABLE tenants DROP COLUMN allowed_domains;

-- ---------------------------------------------------------------- one-time codes
-- One row per email. Codes are stored as HMAC hashes, never in plain text.
CREATE TABLE otp_codes (
    email              text PRIMARY KEY CHECK (email = lower(email)),
    code_hash          text NOT NULL,
    expires_at         timestamptz NOT NULL,
    attempts           int NOT NULL DEFAULT 0,
    last_sent_at       timestamptz NOT NULL,
    window_started_at  timestamptz NOT NULL,   -- start of the current rate-limit hour
    sends_in_window    int NOT NULL DEFAULT 1
);

-- ---------------------------------------------------------------- refresh tokens
-- Rotating refresh tokens, stored hashed. A reused (already rotated) token revokes the whole family.
CREATE TABLE refresh_tokens (
    id           uuid PRIMARY KEY,
    user_id      uuid NOT NULL REFERENCES users(id),
    tenant_id    uuid NOT NULL REFERENCES tenants(id),
    token_hash   text NOT NULL UNIQUE,
    expires_at   timestamptz NOT NULL,
    revoked_at   timestamptz,
    replaced_by  uuid,
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_refresh_user ON refresh_tokens (user_id) WHERE revoked_at IS NULL;

-- ---------------------------------------------------------------- groups
-- Common departure window of all members (shrinks as people join) and the destination.
ALTER TABLE ride_groups
    ADD COLUMN window_start timestamptz,
    ADD COLUMN window_end   timestamptz,
    ADD COLUMN dest_lat     double precision,
    ADD COLUMN dest_lng     double precision;

-- Browsing: open groups of a tenant whose window overlaps mine.
DROP INDEX ix_groups_tenant_open;
CREATE INDEX ix_groups_tenant_open ON ride_groups (tenant_id, window_start, window_end)
    WHERE status IN ('OPEN','FORMING');

-- "My groups" screen.
CREATE INDEX ix_members_user ON group_members (user_id);
