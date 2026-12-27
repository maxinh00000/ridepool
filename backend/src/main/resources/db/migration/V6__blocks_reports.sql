-- Safety: blocking, reporting and suspension (docs/DESIGN.md section 13.2).

-- A suspended user cannot sign in; their sessions are revoked when it happens.
ALTER TABLE users
    ADD COLUMN suspended_at     timestamptz,
    ADD COLUMN suspended_reason text;

-- "Never put me in a group with this person." Private: the blocked user is not told.
-- Matching treats it as symmetric (neither direction may share a group).
CREATE TABLE user_blocks (
    tenant_id  uuid        NOT NULL REFERENCES tenants(id),
    blocker_id uuid        NOT NULL REFERENCES users(id),
    blocked_id uuid        NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (blocker_id, blocked_id),
    CHECK (blocker_id <> blocked_id)
);
CREATE INDEX ix_user_blocks_blocked ON user_blocks (blocked_id);

CREATE TABLE user_reports (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL REFERENCES tenants(id),
    reporter_id     uuid        NOT NULL REFERENCES users(id),
    reported_id     uuid        NOT NULL REFERENCES users(id),
    group_id        uuid        NOT NULL REFERENCES ride_groups(id),
    reason          text        NOT NULL CHECK (reason IN
                        ('HARASSMENT', 'UNSAFE_BEHAVIOUR', 'NO_SHOW', 'DID_NOT_PAY', 'FAKE_PROFILE', 'SPAM', 'OTHER')),
    details         text,
    status          text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'DISMISSED', 'ACTIONED')),
    created_at      timestamptz NOT NULL DEFAULT now(),
    resolved_at     timestamptz,
    resolution_note text,
    CHECK (reporter_id <> reported_id)
);
-- One open report per reporter and person: repeating it must not count as more evidence.
CREATE UNIQUE INDEX ux_user_reports_open ON user_reports (reporter_id, reported_id) WHERE status = 'OPEN';
CREATE INDEX ix_user_reports_reported ON user_reports (reported_id, created_at DESC);
CREATE INDEX ix_user_reports_queue ON user_reports (tenant_id, created_at) WHERE status = 'OPEN';
