# ADR-0008: Reserve drivers atomically in Redis (Lua), with defense in depth

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 3

## Context
Hundreds of dispatch sessions search the same area at once. Two must never offer the same driver, and a driver must
never end up on two trips.

## Decision
Three independent layers:
1. **Index exclusion:** reserving removes the driver from the GEO index, so later searches never see them.
2. **Atomic reservation (`reserve-driver.lua`):** AVAILABLE + fresh position → OFFERED + PENDING offer + expiry entry,
   in one script. Accept, decline and expire each require PENDING, so exactly one wins.
3. **Accept checks the driver's current offer:** even if a stale search result let a second session overwrite an
   offer, the overwritten offer cannot be accepted (DRIVER_GONE).
Plus the source of truth: trip-service's partial unique index "one active trip per driver" (DRIVER_BUSY).

## Alternatives considered
| Option | Why not |
|---|---|
| Distributed lock per driver (Redisson) | Extra round trips; lock-holder crash handling; the state change *is* the lock with Lua |
| `SELECT ... FOR UPDATE` on a drivers table | Puts the 12.5k-writes/s live state back into PostgreSQL |
| Optimistic WATCH/MULTI | Retries under exactly the contention we expect |

## Consequences
- **Positive (measured):** 1,000 riders / 300 drivers at once → 300 assignments to 300 distinct drivers, 0 double
  offers; full-system runs consistent between trips_db and Redis every time.
- **Mutation evidence:** removing reserve's status check alone is caught by the unit race test but *not* by the system
  showcase (layers 1 and 3 still protect it); removing reserve's and accept's checks together fails the showcase with
  5,223 conflicts.
- **Negative:** Redis is on the correctness path; Phase 7 adds replication/failover tests.
