-- Transactional outbox (ADR-0005): events are inserted in the same transaction as the trip change they describe and
-- published to Kafka afterwards by a single relay, in position order (= commit order per trip).
CREATE TABLE outbox (
    position     BIGSERIAL   PRIMARY KEY,
    event_id     UUID        NOT NULL UNIQUE,
    aggregate_id UUID        NOT NULL,            -- Kafka record key: one trip's events stay on one partition, in order
    event_type   VARCHAR(64) NOT NULL,
    payload      JSONB       NOT NULL,            -- the complete EventEnvelope
    created_at   TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);

CREATE INDEX ix_outbox_unpublished ON outbox (position) WHERE published_at IS NULL;
CREATE INDEX ix_outbox_published ON outbox (published_at) WHERE published_at IS NOT NULL;   -- purge
