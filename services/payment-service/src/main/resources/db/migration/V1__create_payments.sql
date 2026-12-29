-- payment-service schema (database-per-service, ADR-0010). Owned by the payment_service role.

-- One payment per trip: a hold at request time, then a capture or a void (ADR-0020).
CREATE TABLE payments (
    trip_id              UUID          PRIMARY KEY,
    rider_id             UUID          NOT NULL,
    currency             CHAR(3)       NOT NULL,
    estimate             NUMERIC(10,2) NOT NULL CHECK (estimate > 0),
    auth_amount          NUMERIC(10,2) NOT NULL CHECK (auth_amount > 0),
    status               VARCHAR(16)   NOT NULL CHECK (status IN ('AUTH_PENDING', 'AUTHORIZED', 'DECLINED', 'AUTH_FAILED',
                             'CAPTURED', 'CAPTURE_FAILED', 'VOIDED', 'VOID_FAILED')),
    psp_authorization_id VARCHAR(64),
    intent               VARCHAR(8)    NOT NULL CHECK (intent IN ('NONE', 'CAPTURE', 'VOID')),
    intent_amount        NUMERIC(10,2) CHECK (intent_amount > 0),
    captured_amount      NUMERIC(10,2),
    shortfall            NUMERIC(10,2) CHECK (shortfall > 0),
    pending_op           VARCHAR(10)   CHECK (pending_op IN ('AUTHORIZE', 'CAPTURE', 'VOID')),
    outcome_unknown      BOOLEAN       NOT NULL,
    attempts             INT           NOT NULL CHECK (attempts >= 0),
    next_attempt_at      TIMESTAMPTZ,  -- NULL: nothing to do until the trip's next event
    lease_owner          UUID,
    lease_until          TIMESTAMPTZ,
    failure_reason       VARCHAR(64),
    version              BIGINT        NOT NULL,
    created_at           TIMESTAMPTZ   NOT NULL,
    updated_at           TIMESTAMPTZ   NOT NULL,

    -- The money rules, enforced by the database too.
    CONSTRAINT ck_payments_never_above_hold CHECK (captured_amount IS NULL OR captured_amount <= auth_amount),
    CONSTRAINT ck_payments_captured_iff CHECK ((status = 'CAPTURED') = (captured_amount IS NOT NULL)),
    CONSTRAINT ck_payments_unknown_has_op CHECK (NOT outcome_unknown OR pending_op IS NOT NULL),
    CONSTRAINT ck_payments_capture_amount CHECK ((intent = 'CAPTURE') = (intent_amount IS NOT NULL))
);
CREATE INDEX ix_payments_due ON payments (next_attempt_at) WHERE next_attempt_at IS NOT NULL;
CREATE INDEX ix_payments_rider ON payments (rider_id, created_at DESC);

-- Audit trail of every provider call (and reconciliation lookup).
CREATE TABLE payment_attempts (
    id          BIGSERIAL   PRIMARY KEY,
    trip_id     UUID        NOT NULL REFERENCES payments (trip_id),
    operation   VARCHAR(10) NOT NULL,
    kind        VARCHAR(10) NOT NULL CHECK (kind IN ('EXECUTE', 'RECONCILE')),
    outcome     VARCHAR(16) NOT NULL,
    detail      VARCHAR(200),
    attempted_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_payment_attempts_trip ON payment_attempts (trip_id, id);

-- Inbox: trip events applied, by event id (redeliveries are recognised and skipped in the same transaction).
CREATE TABLE processed_events (
    event_id     UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_processed_events_at ON processed_events (processed_at);

-- Transactional outbox for payment.events.v1 (platform/outbox).
CREATE TABLE outbox (
    position     BIGSERIAL   PRIMARY KEY,
    event_id     UUID        NOT NULL UNIQUE,
    aggregate_id UUID        NOT NULL,
    event_type   VARCHAR(64) NOT NULL,
    payload      JSONB       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);
CREATE INDEX ix_outbox_unpublished ON outbox (position) WHERE published_at IS NULL;
CREATE INDEX ix_outbox_published ON outbox (published_at) WHERE published_at IS NOT NULL;
