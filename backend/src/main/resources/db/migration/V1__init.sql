-- RidePool schema v1. See docs/DESIGN.md section 7 for the reasoning behind each index.

CREATE EXTENSION IF NOT EXISTS postgis;

-- ---------------------------------------------------------------- tenants & users
CREATE TABLE tenants (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    slug             text NOT NULL UNIQUE,
    name             text NOT NULL,
    allowed_domains  text[] NOT NULL DEFAULT '{}',
    settings         jsonb  NOT NULL DEFAULT '{}',
    plan             text   NOT NULL DEFAULT 'FREE',
    created_at       timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE users (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     uuid NOT NULL REFERENCES tenants(id),
    email         text NOT NULL,
    display_name  text NOT NULL,
    gender        text,
    phone         text,
    rating_avg    numeric(3,2) NOT NULL DEFAULT 0,
    rating_count  int NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, email)
);

-- ---------------------------------------------------------------- groups
CREATE TABLE ride_groups (
    id                uuid PRIMARY KEY,
    tenant_id         uuid NOT NULL REFERENCES tenants(id),
    status            text NOT NULL CHECK (status IN ('OPEN','FORMING','LOCKED','BOOKED','COMPLETED','EXPIRED','CANCELLED')),
    capacity          int  NOT NULL CHECK (capacity BETWEEN 2 AND 7),
    seats_taken       int  NOT NULL DEFAULT 0 CHECK (seats_taken >= 0),
    dest_label        text,
    depart_at         timestamptz,
    confirm_deadline  timestamptz,
    version           bigint NOT NULL DEFAULT 0,
    created_at        timestamptz NOT NULL DEFAULT now(),
    CHECK (seats_taken <= capacity)
);

CREATE INDEX ix_groups_tenant_open ON ride_groups (tenant_id, depart_at)
    WHERE status IN ('OPEN','FORMING');

-- ---------------------------------------------------------------- trip requests
CREATE TABLE trip_requests (
    id               uuid PRIMARY KEY,
    tenant_id        uuid NOT NULL REFERENCES tenants(id),
    user_id          uuid NOT NULL REFERENCES users(id),

    origin_lat       double precision NOT NULL,
    origin_lng       double precision NOT NULL,
    origin_label     text,
    dest_lat         double precision NOT NULL,
    dest_lng         double precision NOT NULL,
    dest_label       text,

    -- Generated from lat/lng so the application never has to keep them in sync.
    origin_geo       geography(Point, 4326)
        GENERATED ALWAYS AS (ST_SetSRID(ST_MakePoint(origin_lng, origin_lat), 4326)::geography) STORED,
    dest_geo         geography(Point, 4326)
        GENERATED ALWAYS AS (ST_SetSRID(ST_MakePoint(dest_lng, dest_lat), 4326)::geography) STORED,

    depart_earliest  timestamptz NOT NULL,
    depart_latest    timestamptz NOT NULL,
    depart_window    tstzrange GENERATED ALWAYS AS (tstzrange(depart_earliest, depart_latest, '[]')) STORED,

    seats            int NOT NULL CHECK (seats BETWEEN 1 AND 4),
    bags             int NOT NULL CHECK (bags BETWEEN 0 AND 6),
    women_only       boolean NOT NULL DEFAULT false,

    status           text NOT NULL CHECK (status IN ('PENDING','MATCHED','CANCELLED','EXPIRED')),
    group_id         uuid REFERENCES ride_groups(id),
    version          bigint NOT NULL DEFAULT 0,
    created_at       timestamptz NOT NULL DEFAULT now(),

    CHECK (depart_latest >= depart_earliest)
);

-- Matching scans only PENDING requests of one tenant.
CREATE INDEX ix_trips_tenant_pending ON trip_requests (tenant_id) WHERE status = 'PENDING';
-- "destination within R metres" / "pickup within R metres" (ST_DWithin).
CREATE INDEX ix_trips_dest_geo   ON trip_requests USING gist (dest_geo);
CREATE INDEX ix_trips_origin_geo ON trip_requests USING gist (origin_geo);
-- "windows that overlap mine" (&& operator).
CREATE INDEX ix_trips_window ON trip_requests USING gist (depart_window);
-- "my trips" screen.
CREATE INDEX ix_trips_user ON trip_requests (tenant_id, user_id, depart_earliest DESC);

-- ---------------------------------------------------------------- membership
CREATE TABLE group_members (
    group_id         uuid NOT NULL REFERENCES ride_groups(id),
    trip_request_id  uuid NOT NULL REFERENCES trip_requests(id),
    user_id          uuid NOT NULL REFERENCES users(id),
    joined_at        timestamptz NOT NULL DEFAULT now(),
    confirmed_at     timestamptz,
    PRIMARY KEY (group_id, trip_request_id),
    -- HARD GUARANTEE: a trip request can be in at most one group, even if application code is wrong.
    CONSTRAINT uq_member_trip UNIQUE (trip_request_id)
);

-- ---------------------------------------------------------------- chat
CREATE TABLE messages (
    id          bigserial PRIMARY KEY,
    tenant_id   uuid NOT NULL REFERENCES tenants(id),
    group_id    uuid NOT NULL REFERENCES ride_groups(id),
    user_id     uuid NOT NULL REFERENCES users(id),
    body        text NOT NULL CHECK (length(body) <= 2000),
    created_at  timestamptz NOT NULL DEFAULT now()
);
-- History pagination and reconnect catch-up ("messages after id X").
CREATE INDEX ix_messages_group ON messages (group_id, id);

-- ---------------------------------------------------------------- fare split
CREATE TABLE fare_splits (
    group_id      uuid NOT NULL REFERENCES ride_groups(id),
    user_id       uuid NOT NULL REFERENCES users(id),
    amount_paise  bigint NOT NULL CHECK (amount_paise >= 0),  -- integers, never floating point money
    paid_at       timestamptz,
    PRIMARY KEY (group_id, user_id)
);

-- ---------------------------------------------------------------- reliability
CREATE TABLE outbox_events (
    id              uuid PRIMARY KEY,
    tenant_id       uuid NOT NULL,
    aggregate_type  text NOT NULL,
    aggregate_id    uuid NOT NULL,
    event_type      text NOT NULL,
    payload         jsonb NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    published_at    timestamptz
);
-- The relay polls only unpublished events.
CREATE INDEX ix_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

CREATE TABLE idempotency_keys (
    key            text NOT NULL,
    tenant_id      uuid NOT NULL,
    user_id        uuid NOT NULL,
    response_code  int  NOT NULL,
    response_body  jsonb,
    created_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, user_id, key)
);
