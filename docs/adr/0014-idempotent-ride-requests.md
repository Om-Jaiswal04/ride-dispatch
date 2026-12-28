# ADR-0014: Idempotent ride requests enforced in the database, in the trip's own transaction

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 1

## Context
Mobile networks drop responses; clients retry. A retried `POST /rides` must never create a second trip, and two
concurrent requests (double tap, two devices) must not either. The plan (§10) listed a generic Idempotency-Key filter.

## Decision
- `Idempotency-Key` is required on `POST /api/v1/rides`, scoped per rider (`PRIMARY KEY (rider_id, key)`), stored with a
  SHA-256 hash of the canonical request and the created trip id — **in the same transaction as the trip insert**.
- Same key + same body → the original trip is returned with `Idempotent-Replayed: true`; same key + different body →
  `422 IDEMPOTENCY_KEY_REUSED`. Keys expire after 24 h (purge job).
- Races are decided by constraints, not by checks: the partial unique index "one active trip per rider" and the key's
  primary key. A request that loses re-reads committed state in a **fresh** transaction and replays the winner.
- Under READ COMMITTED a same-key winner can commit between two statements of the loser; because trip and key commit
  atomically, seeing the winner's trip implies its key is visible, so the active-ride check re-checks the key first.

## Alternatives considered
| Option | Why not |
|---|---|
| Generic servlet filter caching HTTP responses (in Redis/DB) | Needs a separate "in progress" lock protocol and can diverge from the trip write (filter stores the response after the transaction commits; a crash in between breaks exactly-once) |
| Client-generated trip ids (PUT /rides/{id}) | Equally valid; less common for "create" in public APIs, and still needs the active-ride rule |
| Check-then-insert without constraints | Not race-safe |

## Consequences
- **Positive:** exactly-once trip creation per key, proven by 10-way concurrent tests with identical and distinct keys;
  removing the race resolution makes those tests fail (mutation-checked).
- **Negative:** the replay returns the trip's *current* state, not a byte-identical copy of the first response (documented).
- **Revisit when:** other endpoints need idempotency (payments, Phase 6) — reuse the pattern: key + effect in one transaction.
