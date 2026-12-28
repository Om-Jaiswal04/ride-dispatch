# ADR-0002: Live driver state in Redis (GEO + hashes), mutated only through Lua scripts

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 2

## Context
At target scale 50k drivers ping every 4 s (~12.5k writes/s, PLAN.md §3). Every ping overwrites the previous one;
the data is worthless after ~20 s. Matching (Phase 3) needs "AVAILABLE drivers of type T within r metres of a point,
nearest first" in milliseconds, and state changes (go online, ping, stale, offer) race with each other.

## Decision
- One Redis per deployment (cluster-ready): per city `geo:{city}:<TYPE>` GEO sets containing **only AVAILABLE drivers
  inside the service area**, `drv:{city}:<id>` hashes (status, vehicle type, position, last-seen, shift start),
  `seen:{city}` (last-ping ZSET for the sweeper) and a global `shift:<id>` → city routing key.
- `{city}` is a Redis Cluster hash tag: one city's keys share a slot, so a script may touch them atomically.
- **All mutations are Lua scripts** with one declared KEYS layout: go-online, go-offline, update-location, mark-stale,
  acquire-lease. Invariants enforced inside the scripts: pings never create state; out-of-order/duplicate pings are
  dropped (gateway receive time is the ordering key); STALE drivers revive on their next ping; mark-stale re-checks
  freshness so a ping landing mid-sweep wins.
- Live state expires after the maximum shift (12 h) even if a driver never ends it.
- Persistence is off: state is rebuilt from pings within seconds after a Redis restart.

## Alternatives considered
| Option | Why not |
|---|---|
| PostGIS | 12.5k updates/s of constantly moving points churns the GiST index and the WAL for data that expires in seconds |
| In-memory quadtree inside location-service | Stateful service: sharding, failover and sharing with dispatch become hard |
| Redis with MULTI/WATCH | Optimistic retries under contention; Lua gives single-round-trip atomicity |
| H3 cells as the index | Excellent for aggregation (surge, Phase 5); radius queries need k-ring expansion and cell maths — GEOSEARCH does it natively |

## Consequences
- **Positive:** measured with 5,000 simulated drivers: 1,250 pings/s applied, ingest lag p99 9.5 ms, nearby search
  verified against brute-force haversine; every Lua path tested on real Redis and mutation-checked.
- **Negative:** Redis is now on the matching hot path — an outage hides all drivers (fails safe: nobody is offered a
  ride they cannot see). Phase 7 adds Sentinel/replica and chaos tests.
- **Negative:** one script call per ping today; pipelining is a deliberate, measured Phase 8 optimization.
- **Revisit when:** one city outgrows one Redis primary → shard by city (keys are already tagged for it).
