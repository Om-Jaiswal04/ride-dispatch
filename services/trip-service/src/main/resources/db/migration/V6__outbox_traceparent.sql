-- Phase 7: the trace of the request that wrote an event, continued by the relay when it publishes it.
ALTER TABLE outbox ADD COLUMN traceparent VARCHAR(64);
