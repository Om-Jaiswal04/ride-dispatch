# Benchmarks

Every number here was measured, with the setup needed to reproduce it. Failures are recorded too: they are where the
design improved.

> **Erratum (found in Phase 5):** until then, the simulator seeded each driver and rider with `new Random(base + index)`.
> java.util.Random's first outputs for nearby seeds are almost equal. As a result:
> - drivers' **start positions** covered only part of the area (over 5,000 drivers, start latitudes fell in deciles 1–6
>   only);
> - drivers' **first ping delay** clustered in two values, so pings began in near-lockstep and drifted apart by ±200 ms
>   per ping;
> - every **STEADY rider's first request** came after the same "random" gap, so they arrived as one burst.
>
> The Phase 2–4 results below were measured under those conditions: burstier and more clustered than described, which
> is harsher for ingest and dispatch, and does not change their conclusions. Seeds are now mixed with SplitMix64
> (`Seeds`, tested for uniformity). See Phase 5.

## Environment

| | |
|---|---|
| Host | WSL2 (Ubuntu 26.04) on Windows, 16 vCPUs, 15 GB RAM — everything on one machine |
| JVM | Temurin 25.0.5.1, services at `-Xmx384m`, simulator `-Xmx1g` |
| Infra | Docker Compose: PostgreSQL 17.12, Redis 8.4.10, Kafka 4.4.0 (1 broker), Prometheus 3.17, Grafana 13.4 |
| Services | user-service, api-gateway, location-service, realtime-gateway (one instance each) |

## Phase 2 — location pipeline, 5,000 drivers (2026-12-28)

Workload: `simulator` with 5,000 drivers (70% ECONOMY / 20% PREMIUM / 10% XL), one ping every 4 s (±200 ms jitter),
random walk over central Bengaluru, 4 minutes, then an **abrupt stop** (no go-offline) to measure stale detection.

```bash
java -Xmx1g -jar simulator/build/libs/simulator-0.1.0-SNAPSHOT.jar \
  --rd.simulator.drivers=5000 --rd.simulator.duration=4m \
  --rd.simulator.ramp-up=0s --rd.simulator.go-offline-on-exit=false
```

### Run 1 — before bounded concurrency: ❌ failed

All 5,000 drivers called go-online at the same instant.

| Observation | Value |
|---|---|
| Drivers online | **0 / 5,000** |
| Gateway responses | 4,033 × 504 (timeout), 899 × 503 (connection refused), 68 × 500 |
| location-service | `OutOfMemoryError` (384 MB heap); Tomcat acceptor/poller threads died; process unresponsive (killed) |

Root cause and fix: [ADR-0015](adr/0015-bounded-concurrency-load-shedding.md) — virtual threads removed the
thread-pool bulkhead; the gateway pool was unbounded; clients did not back off.

### Run 2 — with load shedding, gateway bulkhead and client backoff: ✅

Same workload, same heap sizes, still **no ramp-up** (worst case).

| Metric | Result | Target (PLAN §16, Phase 2) |
|---|---|---|
| Account setup (signup + login, bcrypt, 48 concurrent) | 5,000 drivers in 94 s | — |
| Drivers online / connected after the storm | **5,000 / 5,000**, 0 client errors | 5,000 |
| Requests shed by location-service (503 + retried by clients) | 3,829 | — |
| Pings published at the edge / applied in Redis | **1,250 / s** / 1,249 / s (= 5,000 ÷ 4 s); 0 dropped | — |
| **Ingest lag** (gateway receipt → applied in Redis) | **p50 5 ms, p99 9.5 ms**; worst 5.2 s during the storm minute | p99 < 2 s |
| Kafka consumer lag (location-service) | 66 records | — |
| Geo index | exactly 3,500 / 1,000 / 500 drivers (matches the mix) | correct |
| Nearby search (rider, 1 km, via gateway) | capped at limit 50; Redis held 55 in range; positions rounded, no ids | correct |
| **Hide time after abrupt stop** | all 5,000 hidden **26 s** after the simulator exited | ≤ 30 s |
| Heap used under load | location 194 MB, gateway 266 MB, realtime 169 MB, user 65 MB | no OOM |
| Invalid pings rejected at the edge | 29 of ~284k — a simulator rounding bug (heading "360.0"), since fixed | — |

Notes:
- Hide time = 20 s stale threshold + 5 s sweeper delay + sweep duration (the sweeper uses a fixed *delay*, so a 5,000
  driver sweep adds ~1 s). The earlier "25 s" estimate ignored the sweep duration.
- Pings are applied with one Redis round trip each. Pipelining is planned for Phase 8 and will be measured against
  this baseline.

## Phase 3 — dispatch, 300 drivers × 1,000 riders at once (2026-12-28)

Full system as separate processes (user, trip, gateway, location, realtime, dispatch) on Compose infrastructure. The
simulator's drivers stream pings, receive offers over their WebSocket and accept 90% after 0–3 s (else decline); riders
request through the gateway and poll their ride. Area: 2 km × 2 km (everyone competes for the same drivers). Vehicle
mix 70/20/10 for drivers (and, from run 2, riders). After every run: `scripts/check_dispatch_consistency.py`.

```bash
java -Xmx1g -jar simulator/build/libs/simulator-0.1.0-SNAPSHOT.jar --rd.simulator.drivers=300 \
  --rd.simulator.riders=1000 --rd.simulator.rider-mode=BURST --rd.simulator.duration=4m \
  --rd.simulator.area.min-lat=12.965 --rd.simulator.area.max-lat=12.983 \
  --rd.simulator.area.min-lng=77.595 --rd.simulator.area.max-lng=77.613
```

| | Run 1 | Run 2 | Run 3 | Supply > demand (300 drivers, 250 riders) |
|---|---|---|---|---|
| Change | baseline | contention re-search, rider fixes | + drained pollers | same as run 3 |
| Rides requested / client errors | 999 / 1 | 1,000 / 0 | 1,000 / 0 | 250 / 0 |
| Assigned / no driver found | 210 / 790 ¹ | 300 / 700 | 300 / 700 | 250 / 0 |
| **Time to first offer** (dispatch, p50 / p95 / p99) | 7.2 / 11.5 / 12.9 s ² | 1.1 / 2.6 / 4.8 s | 1.3 / 3.8 / 5.0 s | **0.38 / 0.63 / 0.71 s** |
| Time to assign (dispatch, p50 / p99, includes driver think time) | 8.6 / 15.7 s ² | 3.0 / 6.4 s | 3.4 / 7.1 s | 2.1 / 5.5 s |
| Rider-observed time to assign p50 | 13.6 s | 4.6 s | 5.1 s | 2.6 s |
| Rider polls / requests shed by trip-service | ~176k / 4,699 | ~21.6k / 1,053 | — / 823 | — |
| Outbox lag (max) | 0.17 s | — | 0.27 s | — |
| **Consistency check** | ✅ | ✅ | ✅ | ✅ |

Notes:
1. Run 1 riders all requested ECONOMY, and only 210 of the 300 drivers are ECONOMY: 210 was full capacity.
2. Run 1 numbers are upper bucket bounds read from the service; the other runs use Prometheus `histogram_quantile`
   (interpolated). Run 3 was first misread the run-1 way (2.1 / 5.7 s) — the method matters when comparing runs.

What the runs taught:
- **Contention on the nearest drivers** (run 1): each ring looked at the 10 nearest drivers; in a burst, sessions that
  lost all 10 to other sessions waited 5 s although free drivers existed further out. Fix: search the ring again when
  every candidate was lost to a race (reserved drivers have left the index).
- **The oversubscribed tail is supply, not speed** (runs 2–3): with 1,000 riders for 300 drivers, late first offers
  come from drivers freed by declines after their think time. Draining the due queue (run 3) removed a real 250
  sessions/s ceiling but did not move that tail — measured to be sure.
- **System latency** (supply > demand): time-to-first-offer p99 0.71 s — PLAN target p99 < 2 s met.
- **Fixed-rate polling is a load generator**: 1,000 riders polling every 0.5 s made trip-service shed thousands of
  requests; backoff cut polls 8×. Phase 4 replaces polling with push.

### Concurrency showcase (CI, every build)

`ConcurrencyShowcaseTest`: 1,000 trips and 300 drivers in one 1.1 km square, all at once, drivers accept after
0–300 ms and decline 10%. Result every run: 300 assignments to 300 distinct drivers, 0 double offers, 700
NO_DRIVER_FOUND, live state identical to the (fake) source of truth; settles in ~25 s (the configured deadline).

## Phase 4 — full trip lifecycle, 300 drivers × 300 steady riders (2026-12-28)

Same full system (6 services + Compose infrastructure). Simulator v3: every accepted ride is driven end to end —
steer to the pickup at 12 m/s, `arrived`, `start` with the code the simulated rider shares, steer to the drop-off,
`complete` — and dispatch returns the driver to service on `TripCompleted`. Unhappy paths on purpose: 3% of drivers
hand the ride back before arrival, 5% type a wrong code first, 5% of riders cancel at a random moment in the first
3 minutes. Area 6.7 × 6.5 km; trips 1–4 km; riders STEADY (mean gap 60 s); 6 minutes, then up to 4 minutes of drain.
trip-service started on the Phase 3 database first: its V3 migration backfilled start codes for 250 in-flight trips
(the new constraints held), then the data was reset for the run.

```bash
java -Xmx1g -jar simulator/build/libs/simulator-0.1.0-SNAPSHOT.jar --rd.simulator.drivers=300 \
  --rd.simulator.riders=300 --rd.simulator.rider-mode=STEADY --rd.simulator.duration=6m --rd.simulator.drain-timeout=4m \
  --rd.simulator.area.min-lat=12.93 --rd.simulator.area.max-lat=12.99 \
  --rd.simulator.area.min-lng=77.57 --rd.simulator.area.max-lng=77.63
```

| Result | |
|---|---|
| Rides requested / client errors / reconnects | 354 / **0** / 0 |
| **Completed end to end** (assigned → arrived → started → completed) | **300** |
| Driver hand-backs → re-dispatched and re-assigned | 14 (14 `DRIVER_ASSIGNED → SEARCHING` transitions) |
| Wrong start codes rejected (422, persisted) | 17 (= 17 trips with `start_code_failures > 0`) |
| Rider cancellations | 8, all within the 2-minute free window (15–117 s after assignment) → no fee, as specified ¹ |
| No-show (driver cancels after waiting 90 s for a code) | 1 (the external WebSocket rider below, who never shares the code) |
| Still riding when the drain ended | 45 (consistent: each driver ON_TRIP for exactly that trip) |
| Rider-observed time to assign p50 / p95 / p99 | 2.6 / 6.7 / 10.6 s (demand ≈ supply; includes polling granularity) |
| Pickup time (assigned → arrived) p50 / p95 | 93 / 257 s at 12 m/s |
| Final fares | ₹60 (minimum) – ₹234, mean ₹103 |
| **Consistency check** (after the run and after the latency run) | ✅ ✅ |

1. Riders can only cancel before arrival and pickups took ~1.5 min, so late (fee) cancels were rare in this mix;
   the fee path is covered by `TripLifecycleIntegrationTest` (clock moved past the window).

### Live updates to a rider (`/ws/rider`)

An external rider (Node 24 WebSocket client, outside the simulator) requested a ride during the run and recorded
every push: `SEARCHING` → `DRIVER_ASSIGNED` after 0.6 s → 25 `DRIVER_LOCATION`s as the car approached (the last one
exactly on the pickup) → `DRIVER_ARRIVED` at 11.2 s → `CANCELLED by DRIVER` at 101.3 s (the 90-s no-show wait).
No push contained the start code; PINGs kept the socket open past the 60-s idle timeout.

Latency, server timestamp → rider socket (5 riders, 100 drivers, same machine and clock):

| Push | Samples | p50 | p95 | p99 / max |
|---|---|---|---|---|
| `DRIVER_LOCATION` (ping received by realtime-gateway → rider socket: Kafka → location-service → Redis Lua → Kafka → realtime-gateway) | 197 | **13 ms** | 15 ms | 17 / 17 ms |
| `TRIP_UPDATE` (event committed → rider socket: outbox relay → Kafka → realtime-gateway) | 20 | 59 ms | 110 ms | — / 110 ms |

### Operations map

Two `GET /api/v1/ops/drivers?city=blr` snapshots 3 s apart through the gateway (operator token): 300 drivers each,
233 had moved (pings every 4 s). Without a token: 401; the page itself (`/ops/map.html`) is public and holds no data.
The page's script was checked with `node --check` and a stubbed smoke test (sign in → render → 401 → refresh → retry
→ stale markers removed); no browser was available in this environment.

## Phase 5 — pricing and surge: rush hour at a hotspot (2026-12-28)

The full system plus pricing-service (7 services). Riders quote first (`POST /api/v1/quotes`), then request with the
signed quote. A **rush hour** sends a share of the requests to pickups within 500–600 m of one point (12.9716, 77.5946)
for 4 minutes. A probe quotes every 15 s from the hotspot and from a **control point** 3.3 km south, and logs both
multipliers. Surge parameters: 5-min window, 15-s interval, sensitivity 0.5, threshold 1.0, α 0.5, spill 0.5, cap 3.00.
Same area as Phase 4 (6.7 × 6.5 km, about 58 H3 cells).

Before the runs, the services started on the Phase 4 database. trip-service's **V4 migration backfilled the
rate cards onto 360 live trips** (ECONOMY 257, PREMIUM 71, XL 32, each with the card that was in effect), and
`scripts/smoke-phase1.sh` passed **20/20** through the gateway. That included quote → ride, replay, `QUOTE_ALREADY_USED`
on reuse and **`INVALID_QUOTE` for a tampered token**.

| | Run 1 ❌ not a hotspot test | Run 2 ⚠️ flawed input | **Run 3 ✅** |
|---|---|---|---|
| Drivers / STEADY riders (mean gap) | 300 / 300 (60 s) | 300 / 100 (2 min) | 300 / 150 (2 min) |
| Rush hour (share, window) | 50%, +2..+6 min | 80%, +2..+6 min | 80%, +3..+7 min |
| `min-demand` | 3 | 3 | **5** |
| Hotspot before the rush | 2.00 at +60 s, already surging | 1.25–1.38 at +90 s | **1.00** throughout |
| First rise after the rush starts | — | — | **+30 s** (2.00), 2.75 after 60 s, 3.00 after 150 s |
| Back to 1.00 after the rush ends | never (3.00 to the end) | about +6 min, then noise | **+6 min 15 s** (5-min window drains, then EMA) |
| Control point during / after the rush | 3.00 (city-wide) | up to 1.19 / up to 1.75 | **≤ 1.28** / up to 1.91 ¹ |
| Rides / completed / client errors | 834 / 716 / 0 | 251 / 228 / 0 | 378 / 341 / 0 |
| Quotes surged | 585 of 834 | 63 of 251 | 107 of 378 |
| Consistency check | ✅ | ✅ | ✅ |

1. **Spill, not local demand.** The control cell never had more than one request a minute, so its own raw surge is
   always 1.00. Cell `886189258bfffff`, about 950 m away on the area's southern edge, had 7 requests in 7 minutes with
   about one available driver nearby. That gives `raw = 1 + 0.5 × (5 − 1) = 3.0`, smoothed to about 2.8, and half the
   excess spills to the control cell: 1.9. Edge cells draw from fewer neighbours, so their supply runs thin.

What the runs taught:
- **Run 1: surge is supply-relative.** Demand about equal to supply keeps the whole fleet busy, so available drivers
  per cell drop to about 0 and the model correctly surges the entire city to the cap. It is a valid test of
  supply exhaustion, not of a hotspot.
- **Run 2: a simulator bug present since Phase 2.** Demand arrived as one burst: all 100 riders' first requests within 5.1 s.
  `new Random(base + index)` gives nearly equal first draws for nearby seeds, so every rider waited the same
  "random" gap. When the rush began, most riders were still on those first trips, and the hotspot cell saw only 21
  rush requests. The same bug clustered driver start positions and first ping delays (see the erratum at the top).
  Fix: SplitMix64-mixed seeds, checked with a chi-square test.
- **Small counts are noise.** With requests spread over about 58 cells, 3 requests in 5 minutes happen in quiet cells
  by chance and made them surge (run 2's control blips). `min-demand` is now 5. In run 3 the hotspot stayed at 1.00
  for 3 minutes before the rush.
- **Decay without any traffic.** After run 1 the fleet went offline (sampled supply 0) while 43 cells were still
  surging. All of them were cleared from Redis about 87 s after the last demand left the window: one 1.00 each, then
  DEL.

## Phase 6 — payments under a faulty provider (2026-12-29)

All 8 services plus the mock provider. payment-service holds `estimate × 1.20` at request and captures the final
fare (or a late-cancellation fee) at the end, or voids the hold. The provider was configured to misbehave:
- 30 ms latency;
- **5%** of requests answered 503 before processing;
- **3%** that **succeed but answer after 5 s** (the client times out at 3 s);
- **3%** of riders always declined.

Simulator: 300 drivers, 150 STEADY riders (mean gap 2 min), 10 minutes plus 3 minutes of drain. Afterwards
`scripts/check_payments.py` compares trips_db, payments_db and the provider's own ledger, and
`scripts/check_dispatch_consistency.py` compares trips_db with Redis.

| Result | |
|---|---|
| Trips / payments / provider holds | 283 / 283 / 246 |
| Completed → captured exactly `min(final fare, hold)`, at the provider too | **216 / 216** (0 shortfalls) |
| Declined holds → trip cancelled by the platform | 37 (7 distinct riders who kept re-requesting); 2 had a driver assigned, both released |
| Cancelled in the free window → hold voided | 2 |
| Still riding at the end → hold in place | 28 |
| Provider calls answered 503 → retried with backoff | 20 (14 authorize, 6 capture) |
| **Succeeded but timed out → reconciled by key, not repeated** | **11** (7 authorize, 4 capture): every one `EXECUTE UNKNOWN` then `RECONCILE SUCCEEDED` |
| Holds at the provider = direct successes + reconciled | 246 = 239 + 7 — no authorization executed twice |
| Captures executed per hold | ≤ 1 for every hold |
| Total captured: payments_db = provider ledger | ₹24,202.40 = ₹24,202.40 |
| Time from request to the hold decision p50 / p95 / max | 158 ms / 1.9 s / 4.3 s (the tail is 503 backoff and reconciliation) |
| Client errors / money consistency / dispatch consistency | 0 / ✅ / ✅ |

Proof beyond this run (in CI): `PaymentSagaProperties` runs 400 random scenarios against the provider's real ledger,
with faults, **worker crashes after the provider answered**, and redelivery. It checks one hold per trip, one capture
per hold, the exact amount charged and every other hold released. It is mutation-checked: per-attempt idempotency keys
produce a double hold, and voiding a hold that is in doubt leaves money held.
`PaymentServiceIntegrationTest` shows 5 competing workers making exactly one provider call per operation.

## Phase 7 — tracing and a chaos suite under load (2026-12-30)

### One ride, one trace

With `RD_OTLP_TRACES_ENDPOINT` / `RD_OTLP_LOGS_ENDPOINT` set, every service exports spans to Tempo and logs to Loki.
For a single ride request, Tempo returned **one trace of 18 spans across 5 services**:
- api-gateway: the client's `POST /api/v1/rides`.
- trip-service: the HTTP handler, then `outbox publish TripRequested` and `trip.events.v1 send`. The relay runs in
  a later transaction on another thread; the trace survives because the outbox row stores its `traceparent`
  ([ADR-0021](adr/0021-tracing-across-persisted-work.md)).
- dispatch-service: `trip.events.v1 process`, the Redis calls, a `dispatch step` per search radius (continued from
  the trace stored in the dispatch session) and `notifications.v1 send`.
- realtime-gateway: `notifications.v1 process` (the offer pushed to the driver) and `trip.events.v1 process`.
- payment-service: `trip.events.v1 process` (the hold).

The driver's accept is a separate HTTP request, so it gets its own trace. That trace carries a **span link** to the
ride's trace, which was confirmed through Tempo's search API.
Loki returned 20 log lines with the ride's `trace_id`, from trip-service and dispatch-service. Grafana links in both
directions: trace to logs and log line to trace.

### Chaos suite

`scripts/chaos_suite.py` starts every service with Redis behind Toxiproxy (`chaos` Compose profile). It then runs the
simulator (300 drivers, 150 STEADY riders, 9 min of load plus 3 min of drain) and injects four faults in sequence.
Afterwards it runs both consistency checkers.

| Time (UTC) | Fault | Evidence it bit | Effect |
|---|---|---|---|
| 04:51:40–04:52:40 | Redis +150 ms (±50) on every call, via Toxiproxy | All Redis traffic went through the proxy (9 client connections) | Mean ingest lag 0.01 s → **17 s**, drained 65 s after the toxic was removed; first-offer p99 3.5 s; `LocationIngestLagHigh` fired |
| 04:53:10 | `kill -9` dispatch-service, restarted 20 s later | Prometheus scrape down 04:53:20–04:53:45; `ServiceDown` fired | Healthy again at 04:53:36; sessions resumed from Redis |
| 04:54:50–04:55:20 | `docker pause` Kafka (whole broker unreachable) | No events delivered for 30 s | First-offer p99 **28 s**; first-offer SLO fast- and slow-burn alerts fired; outbox rows waited and were then published |
| 04:56:30 | `docker restart` PostgreSQL | Container `StartedAt` 04:56:31; `terminating connection due to administrator command` in trip, payment, user and gateway logs | Hikari replaced the broken connections; no request surfaced an error |

| Result | |
|---|---|
| Rides requested / assigned / completed | 234 / 234 / 194 (rider cancellations 3; 37 still riding at the end) |
| Client errors / WebSocket reconnects | **0 / 0** |
| Dispatch consistency (trips_db ↔ Redis) | ✅ no driver on two trips, no orphan, no stuck offer, no trip SEARCHING > 150 s |
| Payment consistency (trips ↔ payments ↔ provider ledger) | ✅ 234 / 234 / 234; captured ₹20,992.94 = ₹20,992.94 |

**Finding for Phase 8.** The Redis fault exposed a latency-bound throughput ceiling. `LocationService.applyPings`
runs one Lua call per driver in the batch, one after another, on 3 consumer threads. At ~150 ms per call that is about
3 / 0.15 ≈ 20 updates/s, against the 75 pings/s that 300 drivers send, so a backlog builds. Pipelining the batch is
on Phase 8's tuning list; this run is its "before".

## Phase 8 — scale: 12,500 pings/s, profiling, tuning (2026-12-30)

**Setup.** Everything on the one host described above: 16 vCPUs, 15 GB, WSL2, plus Gatling 3.17 (`load-tests`,
plain library, no Gradle plugin) on the same machine. The driver used is `scripts/perf_run.py`:
- it starts the system from boot jars and drives one Gatling scenario;
- it reports only a **270-second steady window**, once every virtual user is active, from Prometheus (rates,
  histogram quantiles, process CPU), Redis `INFO commandstats` and Gatling's statistics;
- `--jfr` takes a 60-second JFR profile mid-window;
- `--redis-latency-ms` routes Redis through Toxiproxy.

**Load.** `DriverPingSimulation`: 13,125 drivers (accounts made once by `AccountsSimulation`) log in over 4 minutes,
go online and stream a ping every 1.05 s over the driver WebSocket. That is **12,500 pings/s**, the plan's target.
It puts the same Kafka and Redis load on the system as 50,000 drivers pinging every 4 s, with a quarter of the
sockets: the gateway drops pings closer than 1 s on one connection.

### Location ingest, before and after each change

| Run | Redis | Offered → applied pings/s | Dropped (too old) | Ingest lag p50 / p95 / p99 | Max consumer lag | CPU location / realtime | Redis CPU |
|---|---|---|---|---|---|---|---|
| Before (one Lua call per ping) | local | 12,401 → 4,102 | 8,198/s | 16.7 s / 22.2 s / 22.8 s | 21,288 | 1.14 / 2.92 | 0.32 |
| Before | +1 ms | 12,498 → 1,362 | 10,882/s | 20.0 s / 22.6 s / 22.8 s | 28,498 | 0.47 / 2.63 | 0.11 |
| Batched round trips | local | 12,495 → 12,495 | 0/s | 11 ms / 28 ms / 49 ms | 125 | 1.49 / 3.11 | 0.47 |
| Batched round trips | +1 ms | 12,498 → 12,496 | 0/s | 26 ms / 48 ms / 73 ms | 145 | 1.20 / 2.95 | 0.44 |
| + scripts read once, pings untraced | local | 12,497 → 12,497 | 0/s | 9 ms / 24 ms / 38 ms | 136 | 1.05 / 2.79 | 0.42 |
| + Redis spans off in ingest, linger 25 ms | local | 12,498 → 12,498 | 0/s | 23 ms / 37 ms / 43 ms | 0 | 0.42 / 1.51 | 0.27 |

"Dropped (too old)" means pings that waited in Kafka longer than `max-ping-age` (20 s) and were discarded. A
driver's position on the dispatch map was then 20 s stale.

**1. Batched Redis round trips: 3× the throughput, and latency stops mattering.** The profile of the "before" run is
flat: location-service used only 1.1 cores while falling behind, because it was **waiting**.
- `applyPings` sent one Lua call per driver, sequentially, on 3 consumer threads. Each thread was bounded by
  round-trip time, not CPU.
- With 1 ms of network latency (a cross-zone managed Redis), throughput fell to 1,362 pings/s.

`DriverStateRedis.updateLocations` now sends the whole batch's scripts as asynchronous commands on Lettuce's shared,
multiplexed connection and waits once:
- each ping is still its own atomic script;
- a NOSCRIPT reply (Redis lost its script cache) re-sends just those pings with the script body;
- it is cluster-safe (see the city sharding section below).

Spring's `executePipelined` was rejected for two reasons: it takes a dedicated connection (a new TCP connection per
batch, without a pool), and it does not work on Redis Cluster. Tests replay randomized batches covering every script
path, both one by one and batched, and require identical replies **and** identical Redis state. They are
mutation-checked: without the NOSCRIPT path, the single-node and cluster tests fail.

**2. JFR found per-call overhead nobody had looked for.**
- **10–16% of location-service's CPU:** Spring's `RedisScript.of(Resource)` re-checks the script file's
  last-modified time on every execution. For a resource inside a boot jar, that means building and parsing jar URLs
  per Redis call. Scripts are now read once into strings (driver-state and dispatch's session store).
- **23% of realtime-gateway's CPU:** tracing, with a span per telemetry ping (12.5k/s) from the Kafka template
  observation. Those spans were orphans: location-service consumes in batches, which start no per-record spans.
  Pings now go through an untraced template on the same producer. Notifications, and every other message, are still
  traced.

**3. Configuration that the profile justified.**
- **`linger.ms` 5 → 25 ms in realtime-gateway.** Producer metrics showed 380-byte batches (2–3 pings) and LZ4 saving
  only 30%: pings are keyed over 24 partitions. At 25 ms, batches grew to 1,272 bytes and LZ4 saved 66%. Produce
  requests fell from 176/s to 39/s and the gateway's CPU from 2.79 to 1.51 cores. The cost is +14 ms of ingest p50.
- **Lettuce observations off in location-service** (`management.observations.enable.lettuce: false`). Every ingest
  Redis command was a parentless one-span trace.

These two changes ran together. Their profiles separate them: location-service's tracing share fell from 17% to 4%,
and the larger fetches cut its Kafka-client work. Together they took location-service from 1.05 to 0.42 cores.

**Net:** the same 12,500 pings/s went from **33% applied with 17 s lag** to **100% applied at 43 ms p99**. The two
ingest services now use **1.9 cores instead of 4.6** (counting from the first batched run). Run-to-run noise in
process CPU is about ±0.3 cores; JFR sample counts agree in direction:
- location-service: 2,843 → 2,028 → 769 samples;
- realtime-gateway: 4,349 → 2,787 → 1,269 samples.

A side effect: the freed CPU made driver logins faster during the ramp, with p95 going from 4.9 s to 0.5 s. bcrypt is
deliberately the expensive part of a login.
