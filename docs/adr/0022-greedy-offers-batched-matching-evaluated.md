# ADR-0022: Keep greedy, request-by-request offers; batched optimal matching evaluated and kept ready

- **Status:** Accepted
- **Date:** 2026-12-30
- **Phase:** 8

## Context
Dispatch handles each ride request on its own (ADR-0017): it searches rings around the pickup, reserves the nearest
fresh available driver atomically and offers the ride, then moves on to the next candidate on a decline or timeout.
Within a busy moment, this is **greedy in arrival order**: an early request takes the nearest driver even when a
later request has no other driver nearby. Large platforms batch instead. They collect requests for a few seconds
and solve an assignment problem that minimises total pickup time.

The plan's Phase 8 stretch goal was to measure what batching would buy *here* before building it into the live path.

## What was measured
`dispatch.domain.matching.Matching` implements both strategies:
- **greedy:** in arrival order, each request takes the cheapest free driver;
- **optimal:** the Hungarian algorithm with potentials, O(n²·m). It first maximises the riders served, then minimises
  total pickup ETA, and forbids drivers beyond the 5 km search radius.

`MatchingProperties` (jqwik, 2,000 cases) checks the optimal result against brute force over every partial
assignment. It also checks that greedy is always a valid matching and never beats the optimum.

`BatchedMatchingStudyTest` replays reproducible snapshots of central Bengaluru, 100 per configuration:
- N open requests, 30% of them from a hotspot;
- M free drivers;
- pickup ETA = straight-line distance × 1.35 road factor at 6 m/s.

| Requests | Free drivers | Greedy mean / p95 ETA | Batched mean / p95 ETA | Mean saved | Unserved per batch (greedy / batched) | Solve time |
|---|---|---|---|---|---|---|
| 20 | 20 (1.0×) | 389 s / 971 s | 385 s / 951 s | 1% | 1.16 / 0 | 0.05 ms |
| 20 | 30 (1.5×) | 276 s / 758 s | 253 s / 667 s | 8% | 0.07 / 0 | 0.03 ms |
| 20 | 60 (3.0×) | 167 s / 456 s | 153 s / 392 s | 8% | 0 / 0 | 0.04 ms |
| 50 | 50 (1.0×) | 336 s / 960 s | 338 s / 914 s | −1% | 2.56 / 0 | 0.17 ms |
| 50 | 75 (1.5×) | 226 s / 701 s | 202 s / 584 s | 11% | 0.02 / 0 | 0.11 ms |
| 50 | 150 (3.0×) | 123 s / 384 s | 112 s / 330 s | 9% | 0 / 0 | 0.13 ms |
| 100 | 100 (1.0×) | 296 s / 927 s | 299 s / 860 s | −1% | 4.38 / 0 | 0.82 ms |
| 100 | 150 (1.5×) | 196 s / 663 s | 176 s / 554 s | 10% | 0 / 0 | 0.55 ms |
| 100 | 300 (3.0×) | 101 s / 353 s | 91 s / 292 s | 9% | 0 / 0 | 0.69 ms |

The measurements show three things:
- **Tight supply (as many drivers as requests):** greedy leaves about 5% of riders with no free driver within range,
  because earlier requests took "their" drivers. Batching serves all of them, at about the same mean pickup: the
  riders it rescues have long pickups.
- **Spare supply:** both serve everyone, and batching cuts the mean pickup by 8–11% and the p95 by 13–17%.
- **Computation is not the constraint.** A 100 × 300 batch solves in under a millisecond.

The study assumes that every driver accepts. Real drivers decline (about 8% in our simulations), which erodes an
optimal plan.

## Decision
- **Keep greedy, request-by-request offers on the live path.** The first-offer SLO (99% within 2 s, Phase 7) leaves
  no room for a multi-second batching window. A window under a second sees too few concurrent requests per city at
  this platform's scale to change many assignments.
- **Keep the optimal matcher in the domain, proven and benchmarked,** with this ADR as the adoption plan. Batching
  becomes worth it when one city regularly has dozens of concurrent searches *and* supply runs tight. That shows up
  as `dispatch.no.driver.found` and `dispatch.radius.expansions` rising while drivers sit idle a few kilometres
  away.
- **How it would fit (not built):**
  - each dispatch tick, per city, the poller claims all due SEARCHING sessions;
  - it builds the cost matrix from one GEO search per pickup and runs `Matching.optimal`;
  - it reserves the chosen pairs through the existing atomic `reserve` script. A pair that lost a race (the driver
    went offline, or another instance claimed them) simply stays SEARCHING for the next tick.

  Nothing about reservation, offers or idempotency changes. Only the choice of driver does.

## Consequences
- The trade-off is quantified: about 10% shorter pickups with spare supply, about 5% more riders served when supply
  is tight. The price is a batching delay before the first offer, and plans that depend on acceptance.
- The algorithm, its optimality proof by property test and the study run in CI, so the numbers stay reproducible
  and the code stays correct.
