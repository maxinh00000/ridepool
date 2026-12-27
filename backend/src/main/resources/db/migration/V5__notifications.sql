-- Email notifications (docs/DESIGN.md section 10.2).
-- The notifier consumes rp:events, decides who should hear about each event and writes one row per
-- recipient here; a dispatcher sends the rows over SMTP with retries.

ALTER TABLE users ADD COLUMN email_notifications boolean NOT NULL DEFAULT true;

CREATE TABLE notifications (
    id               uuid PRIMARY KEY,
    tenant_id        uuid NOT NULL REFERENCES tenants(id),
    user_id          uuid NOT NULL REFERENCES users(id),
    event_id         uuid NOT NULL,              -- the outbox event that caused it
    kind             text NOT NULL,              -- MATCHED, LOCKED, BOOKED, ...
    group_id         uuid,
    subject          text NOT NULL,
    body_text        text NOT NULL,
    body_html        text NOT NULL,
    status           text NOT NULL DEFAULT 'PENDING'
                     CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'EXPIRED', 'SKIPPED')),
    attempts         int  NOT NULL DEFAULT 0,
    next_attempt_at  timestamptz NOT NULL DEFAULT now(),
    last_error       text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    sent_at          timestamptz,
    -- Events are delivered at least once; this makes a redelivered event a no-op.
    UNIQUE (event_id, user_id)
);

-- The dispatcher only looks at due PENDING rows.
CREATE INDEX ix_notifications_due ON notifications (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX ix_notifications_user ON notifications (user_id, created_at DESC);
