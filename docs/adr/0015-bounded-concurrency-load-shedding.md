# ADR-0015: Bound concurrency explicitly — load shedding in services, bulkheads at the gateway, backoff in clients

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 2 (found by the 5,000-driver run)

## Context
The first 5,000-driver simulation started every driver at the same instant (a realistic reconnect storm after an
outage or deploy). Result: location-service died with `OutOfMemoryError` on a 384 MB heap and stopped accepting
connections; 4,033 requests timed out at the gateway (504), 899 were refused (503), 68 failed (500); zero drivers
came online. Root causes, from logs and metrics:

1. **Virtual threads removed the implicit bulkhead.** A platform-thread pool (e.g. 200 threads) used to cap in-flight
   requests. With virtual threads every accepted request runs concurrently; ~5,000 stacks + buffers on the heap → OOM.
2. **The gateway's connection pool was unbounded** (Spring Cloud Gateway's default `elastic` pool), so the burst became
   5,000 simultaneous connections into one service, overflowing its accept backlog.
3. **Clients retried nothing**, and would have retried in lockstep if they had.

## Decision
- **Load shedding in every servlet service** (`common-web`, auto-configured, first filter): at most
  `rd.web.load-shedding.max-concurrent-requests` (default 256) in flight; the excess gets an immediate `503` with
  `Retry-After` and a Problem Details body — before authentication, so shed requests cost microseconds and no memory.
  Health endpoints are exempt (an orchestrator must never kill a busy-but-healthy instance).
- **Bulkhead at the gateway:** fixed pool of 500 connections per downstream service; waiting for a connection is
  capped at 3 s; pool exhaustion maps to `503 SERVICE_UNAVAILABLE`.
- **Well-behaved clients:** idempotent calls retry transient failures (connection errors, 429/5xx) with exponential
  backoff and **full jitter**; drivers ramp up over a configurable period. (The simulator implements this; it is the
  documented contract for the mobile apps.)

## Alternatives considered
| Option | Why not |
|---|---|
| Bigger heap | Moves the cliff, doesn't remove it; a bigger storm still kills the service |
| Back to a platform thread pool | Gives the bound back but loses virtual threads' benefits; queueing in a thread pool also holds memory and adds latency for everyone |
| Spring's `@ConcurrencyLimit` (queueing) | Queues instead of shedding; under sustained overload queues only grow |
| Rate limiting per user at the gateway | Complementary (Phase 7) — it protects against abusive clients, not against legitimate bursts |

## Consequences
- **Positive (measured):** the same storm — 5,000 drivers going online at once, same 384 MB heap — now ends with all
  5,000 online and connected, 0 client errors, 3,829 requests shed and transparently retried, no OOM.
- **Negative:** shed requests add latency for the clients that retry (worst ingest lag during the storm minute 5.2 s;
  steady state milliseconds).
- **Negative:** the limits are static guesses per instance; adaptive concurrency limits (e.g. Netflix's gradient
  algorithm) are a possible refinement after Phase 8 profiling.
- **Lesson recorded:** "virtual threads make blocking cheap, not free" — every resource still needs an explicit bound.
