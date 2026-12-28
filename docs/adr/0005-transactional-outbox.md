# ADR-0005: Publish trip events through a transactional outbox

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 3

## Context
Every trip state change must reach other services (dispatch, later payments and notifications). Writing to
PostgreSQL and then publishing to Kafka are two separate systems: a crash between them loses the event (state changed,
nobody told) or, the other way round, publishes an event for a change that rolled back.

## Decision
- `TripStore` writes the trip, its transition rows and one outbox row per event **in the same database transaction**.
  Events are derived from the aggregate's recorded transitions, so no code path can change state without an event.
- `OutboxRelay` publishes unpublished rows to `trip.events.v1` (key = trip id) and marks them published in the same
  transaction, only after Kafka acknowledged the whole batch (acks=all, idempotent producer).
- **One relay at a time** via `pg_try_advisory_xact_lock`: two relays could otherwise publish one trip's events out of
  order. Rows are published by `position`; one trip's rows are in commit order because optimistic locking serializes
  writes to the same trip.
- Delivery is **at-least-once**; consumers are idempotent (session creation is "if absent", other handlers check state).
- Published rows are purged after 7 days; gauges `rd_outbox_pending` and `rd_outbox_lag_seconds`.

## Alternatives considered
| Option | Why not |
|---|---|
| Dual write (DB then Kafka) | Loses or invents events on crashes |
| Kafka transactions + DB | No atomic commit across the two systems without XA |
| Debezium CDC on the outbox | The better long-term relay (no polling, WAL-ordered) but another component to run; planned for Phase 8 — the table is CDC-ready |
| `SELECT ... FOR UPDATE SKIP LOCKED` with many relays | Higher throughput, but loses per-trip ordering across relays |

## Consequences
- **Positive:** no lost or phantom events; measured relay lag ≤ 0.27 s under a 1,000-trip burst; 4 racing relays
  publish each event exactly once (mutation: without the lock, duplicates appeared in 3/3 runs).
- **Negative:** a single active relay caps publish throughput (thousands/s here — ample for ~120 trips/s peak).
- **Negative:** consumers must tolerate duplicates.
