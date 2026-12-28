-- trip-service schema (database-per-service, ADR-010). See docs/PLAN.md §5.1.
-- Columns for later phases (quote id, pickup H3 cell, start OTP) arrive with those phases as new migrations.

CREATE TABLE trips (
    id               UUID          PRIMARY KEY,           -- UUIDv7: time-ordered, also the pagination cursor
    rider_id         UUID          NOT NULL,
    driver_id        UUID,
    city_id          VARCHAR(16)   NOT NULL,
    vehicle_type     VARCHAR(16)   NOT NULL CHECK (vehicle_type IN ('ECONOMY', 'PREMIUM', 'XL')),
    status           VARCHAR(32)   NOT NULL CHECK (status IN
                         ('SEARCHING', 'DRIVER_ASSIGNED', 'DRIVER_ARRIVED', 'IN_PROGRESS',
                          'COMPLETED', 'CANCELLED', 'NO_DRIVER_FOUND')),
    pickup_lat       DOUBLE PRECISION NOT NULL CHECK (pickup_lat BETWEEN -90 AND 90),
    pickup_lng       DOUBLE PRECISION NOT NULL CHECK (pickup_lng BETWEEN -180 AND 180),
    dropoff_lat      DOUBLE PRECISION NOT NULL CHECK (dropoff_lat BETWEEN -90 AND 90),
    dropoff_lng      DOUBLE PRECISION NOT NULL CHECK (dropoff_lng BETWEEN -180 AND 180),
    currency         CHAR(3)       NOT NULL,
    estimated_fare   NUMERIC(10,2) NOT NULL CHECK (estimated_fare >= 0),
    surge_multiplier NUMERIC(4,2)  NOT NULL CHECK (surge_multiplier >= 1),
    final_fare       NUMERIC(10,2) CHECK (final_fare >= 0),
    requested_at     TIMESTAMPTZ   NOT NULL,
    assigned_at      TIMESTAMPTZ,
    arrived_at       TIMESTAMPTZ,
    started_at       TIMESTAMPTZ,
    completed_at     TIMESTAMPTZ,
    cancelled_at     TIMESTAMPTZ,
    cancelled_by     VARCHAR(16)   CHECK (cancelled_by IN ('RIDER', 'DRIVER', 'SYSTEM')),
    cancel_reason    VARCHAR(200),
    version          BIGINT        NOT NULL DEFAULT 0,    -- optimistic locking
    updated_at       TIMESTAMPTZ   NOT NULL,

    -- The same driver/status rule the aggregate enforces, as a last line of defense in the database.
    CONSTRAINT ck_trips_driver_matches_status CHECK (
        (status IN ('SEARCHING', 'NO_DRIVER_FOUND') AND driver_id IS NULL)
        OR (status IN ('DRIVER_ASSIGNED', 'DRIVER_ARRIVED', 'IN_PROGRESS', 'COMPLETED') AND driver_id IS NOT NULL)
        OR status = 'CANCELLED'),
    CONSTRAINT ck_trips_completed_has_fare CHECK ((status = 'COMPLETED') = (final_fare IS NOT NULL))
);

-- INVARIANTS enforced by the database, not only by application code (race-proof under concurrency):
-- a rider has at most one active trip, and so does a driver.
CREATE UNIQUE INDEX ux_trips_active_rider ON trips (rider_id)
    WHERE status IN ('SEARCHING', 'DRIVER_ASSIGNED', 'DRIVER_ARRIVED', 'IN_PROGRESS');
CREATE UNIQUE INDEX ux_trips_active_driver ON trips (driver_id)
    WHERE status IN ('DRIVER_ASSIGNED', 'DRIVER_ARRIVED', 'IN_PROGRESS');

-- History, newest first. UUIDv7 ids sort by creation time, so (rider_id, id) is the whole cursor.
CREATE INDEX ix_trips_rider_history  ON trips (rider_id, id DESC);
CREATE INDEX ix_trips_driver_history ON trips (driver_id, id DESC) WHERE driver_id IS NOT NULL;
-- Reconciler (Phase 3): trips stuck in SEARCHING.
CREATE INDEX ix_trips_searching ON trips (requested_at) WHERE status = 'SEARCHING';

-- Append-only audit trail of every state change.
CREATE TABLE trip_transitions (
    id          BIGSERIAL    PRIMARY KEY,
    trip_id     UUID         NOT NULL REFERENCES trips (id),
    from_status VARCHAR(32),
    to_status   VARCHAR(32)  NOT NULL,
    actor       VARCHAR(16)  NOT NULL CHECK (actor IN ('RIDER', 'DRIVER', 'SYSTEM')),
    actor_id    UUID,
    reason      VARCHAR(200),
    occurred_at TIMESTAMPTZ  NOT NULL
);
CREATE INDEX ix_trip_transitions_trip ON trip_transitions (trip_id, id);

-- Idempotency keys for POST /rides, scoped per rider. Written in the same transaction as the trip,
-- so "trip created" and "key recorded" can never diverge.
CREATE TABLE idempotency_keys (
    rider_id     UUID        NOT NULL,
    key          VARCHAR(64) NOT NULL,
    request_hash CHAR(64)    NOT NULL,
    trip_id      UUID        NOT NULL REFERENCES trips (id),
    created_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (rider_id, key)
);
CREATE INDEX ix_idempotency_keys_created ON idempotency_keys (created_at);
