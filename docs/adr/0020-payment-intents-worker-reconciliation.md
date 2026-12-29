# ADR-0020: Payments as durable intents executed by a leasing worker, with reconciliation by idempotency key

- **Status:** Accepted
- **Date:** 2026-12-29
- **Phase:** 6

## Context
The payment saga (PLAN §9.3) holds money when a ride is requested and captures or releases it when the trip ends.
The provider is remote and fallible:
- it can refuse (decline);
- it can be unavailable (503);
- it can **succeed while the caller times out**, the case that causes double charges when a client "just retries".

Trip events arrive at least once. Several payment-service instances may run at once and may crash at any moment.
The definition of done: no double charge under redelivery and succeeded-but-timed-out; a failed hold cancels the
trip and releases the driver.

## Decision
- **Consumers record intents; they never call the provider.** `trip.events.v1` is applied to a `Payment` state
  machine in Postgres:
  - TripRequested opens a hold of estimate × 1.20;
  - TripCompleted asks for a capture of the final fare;
  - a fee-bearing cancellation asks for a capture of the fee;
  - other cancellations and no-driver-found ask for a void;
  - the first outcome wins.

  Each event is applied at most once, through an inbox (`processed_events`) written in the same transaction. A slow
  provider can therefore never stall the event stream.
- **A worker executes intents.** It claims due rows with `FOR UPDATE SKIP LOCKED` and a lease, calls the provider
  with **no transaction open**, then re-reads under lock, checks the lease is still its own, and records the result.
  Results and events commit together, through the shared outbox (ADR-0005), to `payment.events.v1`.
- **Three rules make a double charge impossible:**
  1. Every operation has a **deterministic idempotency key**: `trip:<id>:authorize|capture|void`.
  2. **Mark before calling.** The operation is marked in flight (`outcome_unknown`) in the claim transaction, before
     the call. A timeout, or a crash between the call and the record, leaves a **RECONCILE** step: look the key up
     (`GET /v1/operations/{key}`). If found, apply the stored outcome; if never seen, retry; if the lookup fails, stay
     unknown.
  3. **Give up only on certainty.** An operation is abandoned only after attempts that certainly did not execute
     (503, not connected). An unknown outcome is reconciled until it is known.

  The client classifies failures honestly, and the database enforces "captured ≤ hold".
- **Amounts:**
  - capture `min(final fare, hold)` and record any shortfall (dunning is out of scope);
  - a void needs no provider call when nothing was ever held.
- **trip-service closes the loop:**
  - a failed hold cancels a not-yet-started trip as SYSTEM, and its TripCancelled releases the driver in dispatch;
  - each trip carries a forward-only projection of its payment status.

## Alternatives considered
| Option | Why not |
|---|---|
| Call the provider from the Kafka listener | A slow or failing provider blocks the partition (all trips on it); retries become redeliveries; a crash mid-call is invisible |
| Hold a DB transaction (row lock) during the provider call | Long transactions and connection exhaustion under provider latency; a lease does the same job without either |
| Retry on timeout without reconciling | Relies entirely on the provider's idempotency window and behaviour; reconciliation makes the unknown explicit and auditable (`payment_attempts`) |
| Orchestrator (Temporal) | Strong option for many-step flows; here a single state machine with a worker is enough and keeps infrastructure small |
| Per-attempt idempotency keys | Exactly the double-charge bug: the property test's mutation with random keys produces two holds for one trip |

## Consequences
- **Positive:**
  - Correctness is proven by a property test against the provider's own books: random faults, crashes after the
    provider answered, redelivery, and mutation-checked.
  - The worker scales horizontally (SKIP LOCKED).
  - Every provider call is in an audit trail.
- **Negative:**
  - Latency: one worker poll interval (200 ms) between intent and call.
  - Payments depend on the provider supporting lookup by idempotency key (common: Stripe, Adyen).
  - A capture above the hold leaves a shortfall to collect later.
