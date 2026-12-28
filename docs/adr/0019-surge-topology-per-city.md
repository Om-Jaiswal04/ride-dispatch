# ADR-0019: Surge as a per-city Kafka Streams processor with wall-clock punctuation

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 5

## Context
Surge per H3 cell (ADR-0003) needs three things:
- demand (ride requests) over a sliding window;
- current supply (available drivers);
- smoothing, so prices do not jitter, and spreading to neighbouring cells.

It must also **decay when demand stops**, including when no events arrive at all. PLAN §8.7 sketched a DSL hopping
window per cell.

## Decision
- **Inputs:**
  - demand is `TripRequested` from `trip.events.v1`, using its `pickupCell`;
  - supply is a per-city sample of available drivers per cell, taken from the dispatch GEO index every 15 s by one
    pricing instance (Redis lease) and published to `surge.supply.v1`.
- **Partition by city, not by cell.** Both inputs are merged and repartitioned by city into one Processor-API
  processor. Spreading to neighbours needs every cell of the city in the same task; partitioning by cell would
  scatter neighbours across partitions and need a second repartition and join. One city's load (even 120
  requests/s) fits one task, and parallelism comes from cities.
- **Wall-clock punctuation** every 15 s recomputes each city:
  - demand from 1-minute buckets over the last 5 minutes (equivalent to a 5-minute window hopping by 1 minute);
  - `raw = clamp(1, 3, 1 + 0.5·(demand/supply − 1))`;
  - EMA with α = 0.5;
  - neighbours get `1 + 0.5·(excess)`.

  The maths is a pure `SurgeModel`.
- **Publishing:** every surging cell is republished each interval to `surge.v1` (key: cell), and a cell that stops
  surging gets exactly one `1.00`. A listener writes Redis `surge:{city}:<cell>` with a 3-minute TTL; values older
  than the TTL are ignored, so a replay never resurrects old surge. If the topology stops, surge expires on its own.
- **Safety:** missing or stale supply (older than 90 s) can never raise surge, only let it decay. Old, replayed
  demand is ignored. Malformed input is filtered, never fatal. Quotes cap published values at 3.00.

## Alternatives considered
| Option | Why not |
|---|---|
| DSL `windowedBy(hopping).count()` per cell | Emits only when events arrive, so surge would never decay in a quiet cell; neighbour spreading needs a second keyed stage |
| A scheduled job reading Redis/DB | Simple, but loses the replayable, partitioned, fault-tolerant state (changelogs) and the topology test driver |
| Interactive queries instead of Redis | Quotes would need RPC routing to the owning instance; Redis keeps the read path trivial and decoupled |
| Supply from location pings | Pings carry no status (on-trip drivers are not supply), and distinct counting per window is expensive; the GEO index is exactly the dispatchable supply |

## Consequences
- **Positive:** surge rises and decays deterministically; it is fully testable with `TopologyTestDriver` and a mocked
  clock; state is fault-tolerant through changelog topics; quotes stay a single Redis GET.
- **Negative:** one task per city bounds the throughput of a single giant city (well beyond our targets); there is one
  multiplier per cell for all vehicle types (per-product surge would be a key extension); demand counts requests,
  not unfulfilled demand.
