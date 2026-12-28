# ADR-0007: Synchronous commands for answers someone waits on; asynchronous events for facts

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 3

## Context
Dispatch must tell trip-service "assign driver D to trip T" while the driver waits on the accept screen, and must learn
facts ("trip requested", "trip cancelled") as they happen.

## Decision
- **Commands needing an authoritative answer → synchronous HTTP** (`/internal/v1/trips/{id}/assignment`,
  `/no-driver-found`): idempotent (retrying a success answers success), 3 bounded attempts, 409 is final, exhausted
  retries mean *unknown*, never "no".
- **Facts → Kafka events** via the outbox (ADR-0005).
- The two paths reinforce each other: when an assignment times out with an unknown outcome, dispatch keeps the driver
  reserved and retries; if the assignment did happen, the `TripDriverAssigned` event completes the session anyway.
- `/internal/**` is not routed by the gateway and requires a service token with the DISPATCHER role (ADR-0016).

## Alternatives considered
| Option | Why not |
|---|---|
| Assignment via events only | The driver would wait on an asynchronous round trip with no clear failure semantics |
| Everything synchronous | Temporal coupling: trip-service down would stop dispatch from even learning about trips |

## Consequences
- **Positive:** a driver gets a definitive answer in milliseconds in the normal case; outages degrade to "confirming".
- **Negative:** the ambiguous-timeout path must be handled explicitly (tested: assignment applied but response lost →
  resolved by the event).
- **Deferred:** a circuit breaker around trip-service calls (Phase 7 hardening); today retries are few and bounded.
