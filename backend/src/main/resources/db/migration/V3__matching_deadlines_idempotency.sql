-- Milestone 2: event routing, confirmation deadlines, idempotent requests.

-- ---------------------------------------------------------------- outbox routing
-- Routing metadata kept out of the payload so the relay never has to parse JSON.
-- For trip events: "<tenantId>:<geohash5 of destination>", hashed to a matching partition.
ALTER TABLE outbox_events ADD COLUMN partition_key text;

-- ---------------------------------------------------------------- deadlines
-- The sweeper looks only at FORMING groups whose deadline has passed.
CREATE INDEX ix_groups_deadline ON ride_groups (confirm_deadline) WHERE status = 'FORMING';

-- ---------------------------------------------------------------- idempotency
-- response_code 0 = request still in progress. request_hash detects a key reused with a different body.
ALTER TABLE idempotency_keys
    ADD COLUMN request_hash text NOT NULL DEFAULT '',
    ADD COLUMN response_content_type text,
    ALTER COLUMN response_body TYPE text USING response_body::text;
CREATE INDEX ix_idempotency_created ON idempotency_keys (created_at);
