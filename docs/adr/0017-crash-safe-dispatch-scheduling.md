# ADR-0017: Dispatch sessions in Redis with visibility-lease due queues and per-session locks

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 3

## Context
A dispatch session lives ~seconds to 2 minutes and needs timers: offer deadlines, "search again in 5 s", "retry the
confirmation". Any dispatch instance may crash at any moment; timers in a JVM die with it.

## Decision
- Session state, tried drivers and a per-city **due queue** (ZSET trip → next step time) live in Redis.
- Pollers **claim** due entries with a visibility lease (`claim-due.lua` pushes each claimed entry 30 s into the future
  instead of removing it). A step that finishes reschedules or unschedules the session; a step that dies leaves the
  entry to reappear for another instance — like an SQS visibility timeout.
- Every step on a session runs under a short Redis lock (owner token, compare-and-delete unlock).
- Offer expiry is driven by the expiry queue **and** by the session's own due entry (scheduled for deadline + 1 s), so
  losing either wake-up cannot strand a driver or a trip; trip-service's reconciler closes anything still SEARCHING
  after 3 minutes.
- Pollers drain everything due per tick, with at most 64 steps in flight (backpressure).

## Alternatives considered
| Option | Why not |
|---|---|
| In-memory schedulers | Lost on crash |
| Redis keyspace notifications | Fire-and-forget; missed while disconnected |
| Kafka delay topics / a workflow engine (Temporal) | Heavier; Temporal is a strong option if flows grow (payments sagas) |

## Consequences
- **Positive:** crash-safe without a coordinator; any instance can continue any session.
- **Negative:** steps must be idempotent (they are: each re-reads state under the lock and re-checks Redis atomically).
