# Ride Dispatch Platform — Architecture & Build Plan

> Production-grade, real-time ride-matching backend. The focus is distributed-systems depth
> (geo-indexing, concurrency, consistency, failure handling), not CRUD.
>
> **Stack (pinned Dec 2026):** Java 25 LTS · Spring Boot 4.2.x · Spring Framework 7.1 · Spring Cloud 2026.0.x ·
> Gradle 9.9 · PostgreSQL 17 · Redis 8 · Apache Kafka 4.4 (KRaft)

## Table of contents
0. [How to read this plan](#0-how-to-read-this-plan)
1. [Scope](#1-scope)
2. [Domain model](#2-domain-model-ubiquitous-language)
3. [Back-of-envelope estimation](#3-back-of-envelope-estimation)
4. [High-level architecture](#4-high-level-architecture)
5. [Data design](#5-data-design)
6. [API & event contracts](#6-api--event-contracts)
7. [Trip state machine](#7-trip-state-machine)
8. [Core algorithms](#8-core-algorithms)
9. [Key flows & race conditions](#9-key-flows-sequence)
10. [Reliability patterns](#10-reliability-patterns)
11. [Tech stack](#11-tech-stack)
12. [Repository structure](#12-repository-structure)
13. [Testing strategy](#13-testing-strategy)
14. [Observability](#14-observability)
15. [Deployment & DevOps](#15-deployment--devops)
16. [Phased roadmap](#16-phased-roadmap)
17. [ADR index](#17-architecture-decision-records)
18. [Risks](#18-risks--mitigations)
19. [Interview talking points](#19-interview-talking-points)

---

## 0. How to read this plan

1. **Scope & requirements** (§1–2) — what we build and, as importantly, what we don't.
2. **Capacity estimation** (§3) — numbers that drive design choices.
3. **Architecture** (§4–6) — services, data, APIs, events.
4. **Hard problems** (§7–10) — matching, concurrency, consistency, failure handling. *This is where the depth is.*
5. **Engineering** (§11–15) — stack, repo layout, testing, observability, deployment.
6. **Roadmap** (§16) — phased milestones with a Definition of Done for each.
7. **ADRs, risks, interview angles** (§17–19).

---

## 1. Scope

### 1.1 Functional requirements
| # | Requirement |
|---|---|
| F1 | Riders & drivers sign up / log in (JWT). |
| F2 | Drivers go online/offline and stream location every ~4 s. |
| F3 | Rider gets a fare quote (pickup → drop), including surge. |
| F4 | Rider requests a ride using the quote; system finds a nearby available driver and sends an offer. |
| F5 | Driver accepts/declines; on decline/timeout → next driver; radius expands; eventually `NO_DRIVER_FOUND`. |
| F6 | Trip lifecycle: assigned → arriving → arrived → started (rider OTP) → completed. |
| F7 | Rider sees assigned driver's live location. |
| F8 | Either party can cancel; driver cancel triggers re-dispatch; late rider cancel incurs a fee. |
| F9 | Payment pre-authorized at request time, captured at completion (simulated PSP). |
| F10 | Ride history for riders and drivers. |

### 1.2 Non-functional requirements (the real project)
| Concern | Target |
|---|---|
| Location ingest | 12.5k pings/s sustained, 25k/s burst |
| Location freshness | p99 < 5 s from ping → visible in geo index |
| Time-to-first-offer | p99 < 2 s after ride request |
| API latency | p99 < 200 ms (excluding async work) |
| Correctness | **A driver is never assigned to two trips. A rider never has two active trips. No double charges.** |
| Availability | 99.9% for ride-request path; graceful degradation if Redis/Kafka impaired |
| Scalability | Horizontal scaling of every service; shard by city |
| Observability | Every request traceable end-to-end across Kafka hops |

### 1.3 Non-goals (scope protection)
- Real mobile apps → **simulator** + minimal map page.
- Real payment provider → mock PSP with injectable failures.
- Multi-region active-active.
- ML-based ETA → haversine first, then OSRM for road routing.
- Pooling, scheduled rides, driver onboarding/KYC.

---

## 2. Domain model (ubiquitous language)

| Term | Meaning |
|---|---|
| **Rider** | User requesting a ride |
| **Driver** | User fulfilling it; has one active **Vehicle** of a type (ECONOMY, PREMIUM, XL) |
| **Quote** | Signed, time-limited price for (pickup, drop, vehicleType) |
| **Trip** | Aggregate root; owns lifecycle state machine; source of truth |
| **Dispatch Session** | Ephemeral search process for one trip (radius, attempts, tried drivers) |
| **Offer** | Time-boxed proposal of a trip to one driver (15 s TTL) |
| **Driver State** | Live ephemeral data: status, location, last-seen (Redis) |
| **Cell** | H3 hexagon used for surge/supply-demand aggregation |

**Driver status:** `OFFLINE → AVAILABLE ⇄ OFFERED → ON_TRIP → AVAILABLE` (+ `STALE` when heartbeats stop).

---

## 3. Back-of-envelope estimation

City-scale assumptions — these drive the design.

| Metric | Calculation | Result |
|---|---|---|
| Active drivers (peak) | given | 50,000 |
| Location writes | 50k ÷ 4 s | **12,500/s** |
| Ping payload | ~120 B | ~1.5 MB/s ingest |
| Rides/day | given | 1M |
| Avg ride requests | 1M ÷ 86,400 | ~12/s |
| Peak ride requests | 10× avg | **~120/s** |
| Offers | ~2.5 offers/ride | ~300/s peak |
| Trip row + events | ~3 KB | ~3 GB/day Postgres |
| Location history (Kafka, 24 h retention) | 1.5 MB/s × 86,400 | ~130 GB/day (pre-compression) |
| Redis live state | 50k drivers × ~300 B | **~15 MB** (tiny) |

**Conclusions:**
1. Location is **write-heavy, ephemeral** → in-memory (Redis), *not* Postgres.
2. Trips are **low-volume, correctness-critical** → Postgres with ACID.
3. Ride requests are bursty with heavy async work → Kafka.
4. All live state fits in one Redis; sharding by city is for **blast radius & growth**, not size.

---

## 4. High-level architecture

### 4.1 Service map

```
   ┌────────────┐      ┌────────────┐      ┌────────────────────┐
   │ Rider App  │      │ Driver App │      │ Simulator (N bots) │
   └─────┬──────┘      └─────┬──────┘      └─────────┬──────────┘
    REST │  WS          REST │  WS                   │
         ▼                   ▼                       ▼
 ┌────────────────────┐   ┌──────────────────────────────────┐
 │    API Gateway     │   │        Realtime Gateway          │
 │ Spring Cloud GW    │   │  WebFlux WebSocket (Netty)       │
 │ JWT · rate limit   │   │  conn registry · push fan-out    │
 └──┬─────┬─────┬─────┘   └───┬───────────────────▲──────────┘
    │     │     │             │ pings             │ push (Redis pub/sub
    │     │     │             ▼                   │  channel per node)
    │     │     │   ┌───────────────────────────────────────────────────┐
    │     │     │   │                    KAFKA (KRaft)                  │
    │     │     │   │ driver.location.v1 · trip.events.v1 ·             │
    │     │     │   │ dispatch.events.v1 · payment.events.v1 ·          │
    │     │     │   │ notifications.v1 · surge.v1                       │
    │     │     │   └──┬──────────┬────────────┬───────────┬────────────┘
    │     │     │      ▼          ▼            ▼           ▼
    │     │     │ ┌──────────┐ ┌──────────┐ ┌─────────┐ ┌──────────┐
    │     │     └►│ Location │ │ Dispatch │ │ Pricing │ │ Payment  │
    │     │       │ Service  │ │ Service  │ │ Service │ │ Service  │
    │     │       └────┬─────┘ └─┬──────┬─┘ └────┬────┘ └────┬─────┘
    │     │            │         │      │ sync   │ (Kafka    │
    │     │            ▼         ▼      │ assign │ Streams)  ▼
    │     │       ┌──────────────────┐  │        │      ┌──────────┐
    │     │       │      REDIS       │◄─┼────────┘      │ Postgres │
    │     │       │ GEO · driver     │  │               │ payments │
    │     │       │ state · offers · │  ▼               └──────────┘
    │     │       │ surge · idem.    │ ┌──────────────┐
    │     │       └──────────────────┘ │ Trip Service │──► Postgres (trips,
    │     └───────────────────────────►│ state machine│     outbox, inbox)
    │                                  └──────────────┘
    └──► User Service ──► Postgres (users, drivers, vehicles)
```

### 4.2 Service responsibilities

| Service | Owns | Store | Style | Why separate |
|---|---|---|---|---|
| **api-gateway** | Routing, JWT validation, rate limiting, CORS | Redis (rate-limit) | Reactive (SCG) | Single edge, cross-cutting concerns |
| **user-service** | Riders, drivers, vehicles, auth, JWKS | Postgres `users_db` | MVC + virtual threads | Different change cadence & security boundary |
| **realtime-gateway** | WS connections, ping ingest, push delivery | Redis (conn registry) | **WebFlux** | Connection-heavy; needs Netty/non-blocking |
| **location-service** | Live driver index, heartbeats, stale sweeping | Redis | Kafka consumer | Write-heavy hot path, independent scaling |
| **dispatch-service** | Matching, offers, timeouts, radius expansion | Redis | Kafka consumer + REST | Core algorithm; CPU-bound; independent scaling |
| **trip-service** | Trip aggregate, state machine, history | Postgres `trips_db` | MVC + outbox | **Source of truth**; strong consistency |
| **pricing-service** | Quotes, surge computation | Redis + Kafka Streams state | Streams + REST | Stream processing workload |
| **payment-service** | Pre-auth, capture, refunds, reconciliation | Postgres `payments_db` | Kafka consumer (saga) | Financial isolation, idempotency |
| **simulator** | Fake drivers/riders | — | Virtual threads | Load generation & demo |

> **Architect's note:** 8 services is a lot for one person. We **don't build them all at once** — Phase 1 starts with
> 3 services and grows (§16). Each service is justified by a *different scaling profile or consistency model*.

### 4.3 Communication rules (ADR-007)
- **Commands needing an immediate, authoritative answer → synchronous REST** (e.g., dispatch → trip "assign driver X to trip Y").
- **Facts that already happened → asynchronous Kafka events** (e.g., `TripRequested`, `TripCompleted`, `DriverLocationUpdated`).
- **No sync call chains deeper than 2 hops.** Every sync call has timeout + circuit breaker + fallback.

---

## 5. Data design

### 5.1 Postgres — trip-service (`trips_db`)

```sql
CREATE TABLE trips (
  id               UUID PRIMARY KEY,               -- UUIDv7 (time-ordered → index locality)
  rider_id         UUID NOT NULL,
  driver_id        UUID,
  city_id          VARCHAR(16) NOT NULL,
  vehicle_type     VARCHAR(16) NOT NULL,
  status           VARCHAR(32) NOT NULL,
  pickup_lat       DOUBLE PRECISION NOT NULL,
  pickup_lng       DOUBLE PRECISION NOT NULL,
  drop_lat         DOUBLE PRECISION NOT NULL,
  drop_lng         DOUBLE PRECISION NOT NULL,
  pickup_h3        VARCHAR(16) NOT NULL,
  quote_id         VARCHAR(64) NOT NULL,
  estimated_fare   NUMERIC(10,2) NOT NULL,
  surge_multiplier NUMERIC(4,2) NOT NULL,
  final_fare       NUMERIC(10,2),
  start_otp_hash   VARCHAR(100),
  cancel_reason    VARCHAR(64),
  cancelled_by     VARCHAR(16),
  requested_at     TIMESTAMPTZ NOT NULL,
  assigned_at      TIMESTAMPTZ,
  started_at       TIMESTAMPTZ,
  completed_at     TIMESTAMPTZ,
  cancelled_at     TIMESTAMPTZ,
  version          BIGINT NOT NULL DEFAULT 0,      -- optimistic locking
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- INVARIANT enforced by the DB, not just app code:
-- a rider can have at most ONE active trip; same for a driver.
CREATE UNIQUE INDEX ux_trips_active_rider ON trips(rider_id)
  WHERE status IN ('SEARCHING','DRIVER_ASSIGNED','DRIVER_ARRIVED','IN_PROGRESS');
CREATE UNIQUE INDEX ux_trips_active_driver ON trips(driver_id)
  WHERE status IN ('DRIVER_ASSIGNED','DRIVER_ARRIVED','IN_PROGRESS');

CREATE INDEX ix_trips_rider_hist  ON trips(rider_id, created_at DESC, id);
CREATE INDEX ix_trips_driver_hist ON trips(driver_id, created_at DESC, id);
CREATE INDEX ix_trips_searching   ON trips(status, requested_at) WHERE status = 'SEARCHING'; -- reconciler

CREATE TABLE trip_transitions (            -- audit log, append-only
  id BIGSERIAL PRIMARY KEY,
  trip_id UUID NOT NULL REFERENCES trips(id),
  from_status VARCHAR(32), to_status VARCHAR(32) NOT NULL,
  actor_type VARCHAR(16) NOT NULL, actor_id UUID,
  metadata JSONB, occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE outbox (                      -- transactional outbox
  id UUID PRIMARY KEY,
  aggregate_type VARCHAR(32) NOT NULL,
  aggregate_id   UUID NOT NULL,            -- → Kafka key (ordering per trip)
  event_type     VARCHAR(64) NOT NULL,
  payload        JSONB NOT NULL,
  headers        JSONB,                    -- traceparent etc.
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  published_at   TIMESTAMPTZ
);
CREATE INDEX ix_outbox_unpublished ON outbox(created_at) WHERE published_at IS NULL;

CREATE TABLE processed_events (            -- inbox / idempotent consumer
  consumer VARCHAR(64) NOT NULL,
  event_id UUID NOT NULL,
  processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (consumer, event_id)
);

CREATE TABLE idempotency_keys (
  key VARCHAR(100) PRIMARY KEY, user_id UUID NOT NULL,
  request_hash VARCHAR(64) NOT NULL, response_status INT, response_body JSONB,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

### 5.2 Postgres — user-service & payment-service (summary)
- `users(id, role, name, phone UNIQUE, email UNIQUE, password_hash, created_at)`
- `drivers(user_id PK, city_id, rating NUMERIC(3,2), total_trips, acceptance_rate, status)`
- `vehicles(id, driver_id, plate UNIQUE, type, capacity, active)`
- `refresh_tokens(id, user_id, token_hash, expires_at, revoked)`
- `payments(id, trip_id UNIQUE, rider_id, amount_authorized, amount_captured, currency, status, provider_ref, idempotency_key UNIQUE, version, timestamps)`
- `payment_attempts(id, payment_id, op, status, error_code, attempted_at)` — reconciliation trail

### 5.3 Redis key design (live state)

Cluster-safe: `{city}` hash-tag keeps a city's keys in one slot so Lua scripts can touch them atomically.

| Key | Type | Purpose | TTL |
|---|---|---|---|
| `geo:{blr}:ECONOMY` | GEO (ZSET) | **Available** drivers only, per city+vehicle type | — |
| `drv:{blr}:<driverId>` | HASH | status, lat, lng, ts, vehicleType, tripId, offerId | — |
| `seen:{blr}` | ZSET | score = last ping ts → stale sweeper | — |
| `offer:{blr}:<offerId>` | HASH | tripId, driverId, expiresAt, state | 30 s |
| `offers:expiry:{blr}` | ZSET | score = expiry ts → timeout poller | — |
| `dsess:{blr}:<tripId>` | HASH + SET | radius, attempt, startedAt, tried driverIds | 5 min |
| `surge:{blr}:<h3cell>` | STRING | multiplier | 3 min |
| `conn:<userId>` | STRING | realtime-gateway node id holding the socket | 60 s (refreshed) |
| `idem:<key>` | STRING | fast-path idempotency cache | 24 h |

---

## 6. API & event contracts

### 6.1 REST (versioned, RFC 9457 Problem Details errors, cursor pagination)

**Auth (user-service)**
```
POST /api/v1/auth/signup          {role, name, phone, email, password}
POST /api/v1/auth/login           → {accessToken (15m), refreshToken (7d)}
POST /api/v1/auth/refresh
GET  /.well-known/jwks.json       (gateway fetches public keys)
```

**Rider**
```
POST /api/v1/quotes                 {pickup{lat,lng}, drop{lat,lng}, vehicleType}
     → 200 {quoteId, fare, surgeMultiplier, etaToPickupSec, expiresAt, signature}
POST /api/v1/rides                  Header: Idempotency-Key   Body: {quoteId, signature}
     → 202 {rideId, status:"SEARCHING"}      409 if active ride exists
GET  /api/v1/rides/{rideId}
POST /api/v1/rides/{rideId}/cancel  {reason}
GET  /api/v1/riders/me/rides?cursor=...&limit=20
```

**Driver**
```
PUT  /api/v1/drivers/me/availability  {status: AVAILABLE|OFFLINE}
POST /api/v1/offers/{offerId}/accept  → 200 {rideId,...} | 409 OFFER_EXPIRED | 409 TRIP_UNAVAILABLE
POST /api/v1/offers/{offerId}/decline
POST /api/v1/rides/{rideId}/arrived
POST /api/v1/rides/{rideId}/start     {otp}
POST /api/v1/rides/{rideId}/complete  {endLat, endLng}
POST /api/v1/rides/{rideId}/cancel    {reason}
```

**WebSocket (realtime-gateway)** — `wss://.../ws?token=<jwt>`
```
→ driver sends: {"type":"LOC","lat":..,"lng":..,"heading":..,"speed":..,"ts":..}
← driver gets:  {"type":"OFFER","offerId":..,"pickup":..,"fare":..,"expiresAt":..}
← rider gets:   {"type":"TRIP_UPDATE","status":"DRIVER_ASSIGNED","driver":{...}}
← rider gets:   {"type":"DRIVER_LOC","lat":..,"lng":..,"etaSec":..}   (throttled 2 s)
```

### 6.2 Kafka topics

| Topic | Key | Partitions | Retention | Producers → Consumers |
|---|---|---|---|---|
| `driver.location.v1` | driverId | 24 | 24 h | realtime-gw → location-svc, pricing (supply) |
| `trip.events.v1` | tripId | 12 | 7 d | trip-svc (outbox) → dispatch, payment, pricing, notify |
| `dispatch.events.v1` | tripId | 12 | 7 d | dispatch → trip-svc, notify |
| `payment.events.v1` | tripId | 6 | 7 d | payment → trip-svc |
| `notifications.v1` | userId | 12 | 1 d | all → realtime-gw |
| `surge.v1` | h3cell | 6 | compacted | pricing (Streams) → pricing |
| `*.DLT` | same | same | 14 d | dead-letter for poison messages |

**Event envelope** (all events):
```json
{
  "eventId": "uuid", "eventType": "TripRequested", "schemaVersion": 1,
  "aggregateId": "tripId", "occurredAt": "2026-12-28T10:00:00Z",
  "producer": "trip-service", "payload": { ... }
}
```
W3C `traceparent` travels in Kafka **headers** → one trace across all hops. Schema evolution rule: additive-only
within a version; breaking change → new `.v2` topic.

**Core events:** `TripRequested`, `TripDriverAssigned`, `TripDriverArrived`, `TripStarted`, `TripCompleted`,
`TripCancelled`, `TripNoDriverFound`, `OfferCreated`, `OfferExpired`, `OfferDeclined`, `PaymentAuthorized`,
`PaymentCaptured`, `PaymentFailed`.

---

## 7. Trip state machine

```
                ┌─────────────── rider cancel ──────────────────┐
                │                                               ▼
  [SEARCHING] ──driver accepted──► [DRIVER_ASSIGNED] ──arrived──► [DRIVER_ARRIVED]
     │  ▲                              │       │                     │
     │  └──── driver cancels ──────────┘       │ rider cancel        │ start(OTP ok)
     │        (re-dispatch)                    ▼ (fee if > 2 min)    ▼
     │                                    [CANCELLED]          [IN_PROGRESS]
     ├── timeout ──► [NO_DRIVER_FOUND]                               │ complete
     └── rider cancel ──► [CANCELLED]                                ▼
                                                               [COMPLETED] ──► payment saga
```

**Implementation (ADR-006):** hand-rolled, immutable **transition table** in the domain layer — *not* Spring
Statemachine (heavyweight, hard to test, hides logic in config).

```java
public enum TripStatus {
  SEARCHING, DRIVER_ASSIGNED, DRIVER_ARRIVED, IN_PROGRESS,
  COMPLETED, CANCELLED, NO_DRIVER_FOUND;

  private static final Map<TripStatus, Set<TripStatus>> ALLOWED = Map.of(
      SEARCHING,       EnumSet.of(DRIVER_ASSIGNED, CANCELLED, NO_DRIVER_FOUND),
      DRIVER_ASSIGNED, EnumSet.of(DRIVER_ARRIVED, CANCELLED, SEARCHING),
      DRIVER_ARRIVED,  EnumSet.of(IN_PROGRESS, CANCELLED),
      IN_PROGRESS,     EnumSet.of(COMPLETED),
      COMPLETED,       EnumSet.noneOf(TripStatus.class),
      CANCELLED,       EnumSet.noneOf(TripStatus.class),
      NO_DRIVER_FOUND, EnumSet.noneOf(TripStatus.class));

  public boolean canTransitionTo(TripStatus next) { return ALLOWED.get(this).contains(next); }
}
```
Every transition = **one DB transaction**: update trip (`@Version` check) + insert `trip_transitions` + insert
`outbox`. Property-based tests (jqwik) generate random event sequences and assert invariants (terminal states are
never left, etc.).

---

## 8. Core algorithms

### 8.1 Location ingest pipeline
```
Driver WS ─► realtime-gw ─► Kafka driver.location.v1 (key=driverId)
                              └─► location-svc consumer (batch 500, ~50 ms linger)
                                    └─► Redis pipeline: Lua UPDATE_LOCATION per ping
```
- **Why Kafka in front of Redis?** Absorbs bursts, enables replay after Redis loss, fan-out to other consumers
  (pricing supply, analytics), decouples gateway from storage. Cost: ~10–50 ms latency — irrelevant at a 4 s ping interval.
- **Out-of-order / duplicate pings:** Lua drops ping if `ts <= stored ts`.
- **`UPDATE_LOCATION` Lua (atomic):**
  1. `HSET drv:... lat lng ts`
  2. `ZADD seen:{city} ts driverId`
  3. **Only if** status = `AVAILABLE` → `GEOADD geo:{city}:{type}`
  4. If status = `ON_TRIP` → publish to rider live-tracking channel (throttled)
- **Stale sweeper** (every 5 s, single leader via `SET NX` lease): `ZRANGEBYSCORE seen 0 (now-30s)` → for each,
  Lua re-checks ts (avoid race with a fresh ping) → remove from GEO, status = `STALE`.

### 8.2 Candidate search (ADR-002: Redis GEO now, H3 for aggregation)
```
GEOSEARCH geo:{blr}:ECONOMY FROMLONLAT lng lat BYRADIUS r km ASC COUNT 50 WITHDIST
```
- **Radius expansion:** 1 km → 2.5 km → 5 km (ring by ring when the current ring is exhausted), global session
  timeout 120 s → `NO_DRIVER_FOUND`.
- Filter: not in `tried`, (optionally) acceptance threshold, vehicle type (already by key).
- **Why not PostGIS?** 12.5k writes/s of constantly-mutating points → GiST index churn and WAL bloat.
  **Why not in-memory quadtree?** Stateful → horizontal scaling & failover get hard. Redis GEO (geohash-encoded
  ZSET) gives O(log N + M) queries, atomic Lua, and shared state.

### 8.3 Ranking
```
score = w1·ETA_sec + w2·(−idle_minutes) + w3·(5 − rating) + w4·(1 − acceptance_rate)
```
- v1 ETA = haversine × 1.35 road factor ÷ avg city speed.
- v2 ETA = **OSRM** container (real road network, `/table` API for many-to-one). Circuit breaker → fallback to haversine.
- `idle_minutes` gives **fairness** — drivers waiting longest get priority.

### 8.4 Offer strategy
- **v1 — Sequential single offer:** offer top driver; 15 s to accept/decline/timeout → next. Simple, fair, slower.
- **v2 — Parallel top-K broadcast (K=3), first-accept-wins:** atomic `SET trip:{city}:<id>:winner driverId NX`
  on accept; losers get "ride taken" and are released. Faster matching, slightly worse driver UX.
- **v3 — Batched global matching (stretch):** collect requests per city in 2 s windows, build rider×driver ETA cost
  matrix, solve with the **Hungarian algorithm** (or greedy for big matrices). Minimizes total ETA city-wide
  instead of locally greedy.

### 8.5 Driver reservation — the key correctness primitive (ADR-008)
Two dispatch instances serving two nearby riders both find driver D as best. **Only one may offer to D.**

```lua
-- RESERVE_DRIVER   KEYS: drv:{c}:<id>, geo:{c}:<type>, offer:{c}:<offerId>, offers:expiry:{c}
-- ARGV: driverId, tripId, offerId, expiresAtMs
if redis.call('HGET', KEYS[1], 'status') ~= 'AVAILABLE' then return 0 end
redis.call('HSET', KEYS[1], 'status', 'OFFERED', 'offerId', ARGV[3], 'tripId', ARGV[2])
redis.call('ZREM', KEYS[2], ARGV[1])                       -- invisible to other searches
redis.call('HSET', KEYS[3], 'tripId', ARGV[2], 'driverId', ARGV[1], 'state', 'PENDING')
redis.call('PEXPIRE', KEYS[3], 30000)
redis.call('ZADD', KEYS[4], ARGV[4], ARGV[3])              -- schedule timeout
return 1
```
Return 0 → try next candidate. **Why Lua over Redisson lock or DB row lock?** One round-trip, truly atomic, no
lock-holder-crash problem, and the state change *is* the lock. Companion scripts: `ACCEPT_OFFER` (PENDING →
ACCEPTED only if not expired & driver matches), `RELEASE_DRIVER` (OFFERED/ON_TRIP → AVAILABLE + GEOADD last
position), `EXPIRE_OFFER`.

### 8.6 Offer timeouts
- ❌ Redis keyspace notifications — fire-and-forget, lost on disconnect.
- ❌ In-memory `ScheduledExecutor` — lost on instance crash.
- ✅ ZSET `offers:expiry:{city}` polled every 250 ms; Lua atomically `ZRANGEBYSCORE ... LIMIT 0 100` + `ZREM` →
  each expired offer claimed by exactly one instance → expire offer, release driver, advance dispatch session.
  Crash-safe because state lives in Redis, not the JVM.

### 8.7 Surge pricing (Kafka Streams)
- **Demand:** `TripRequested` re-keyed by `pickup_h3` at **res 8** (~0.7 km² hexagons).
- **Supply:** available-driver counts per cell (sampled from location events).
- Hopping window 5 min / advance 1 min → `ratio = demand / max(supply, 1)`.
- `multiplier = clamp(1.0, 3.0, 1 + k·(ratio − threshold))`, EMA-smoothed (no price jitter), spread to neighbors
  via `gridDisk(cell, 1)` (prevents "walk 200 m to dodge surge").
- Output → compacted topic `surge.v1` → consumer writes `surge:{city}:<cell>` in Redis.
- **Signed quotes (ADR-012):** `quoteId + HMAC(riderId|pickup|drop|type|fare|expiresAt)`; trip-service verifies the
  signature **without calling pricing** → no sync dependency, no tampering.

---

## 9. Key flows (sequence)

### 9.1 Request → assignment (happy path)
```
Rider      Gateway    Trip-svc        Kafka         Dispatch-svc      Redis       Driver(WS)
  │ POST /rides (Idem-Key)│               │               │               │            │
  │──────────►│──────────►│ verify quote sig, idem check   │               │            │
  │           │           │ TX{ insert trip SEARCHING      │               │            │
  │           │           │     + transition + outbox }    │               │            │
  │◄── 202 ───│◄──────────│ (partial unique idx blocks 2nd active trip)    │            │
  │           │           │ relay ──TripRequested────────►│               │            │
  │           │           │               │──────────────►│ GEOSEARCH ───►│            │
  │           │           │               │               │ rank          │            │
  │           │           │               │               │ RESERVE (Lua)►│ 1          │
  │           │           │               │◄─OfferCreated─│               │            │
  │           │           │               │──── notifications ─► realtime-gw ─OFFER───►│
  │           │           │               │               │◄──── POST /offers/x/accept─│
  │           │           │               │               │ ACCEPT (Lua) ►│ ok         │
  │           │           │◄── SYNC assign(trip, driver) ─│ (timeout 2s, CB)           │
  │           │           │ TX{ SEARCHING→DRIVER_ASSIGNED @Version + outbox }           │
  │           │           │──── 200 ─────────────────────►│ mark ON_TRIP ►│            │
  │           │           │               │               │──── 200 accepted ─────────►│
  │◄═══ WS TRIP_UPDATE (via TripDriverAssigned → notify) ═│               │            │
```

### 9.2 Race conditions you must handle (and test)

| Race | Failure | Resolution |
|---|---|---|
| Two dispatchers pick same driver | Double offer | `RESERVE_DRIVER` Lua — only one flips AVAILABLE→OFFERED |
| Driver accepts as offer expires | Ghost assignment | `ACCEPT_OFFER` Lua checks state==PENDING & expiry; sweeper and accept are mutually exclusive on the same hash |
| Rider cancels while driver accepts | Driver assigned to cancelled trip | Trip-svc is arbiter: `@Version` optimistic lock → one transition wins; on assign 409 dispatch releases driver |
| Driver accepts in 2nd tab / retry | Duplicate assign | Assign is idempotent: same (trip, driver) → 200; different driver → 409 |
| Kafka redelivers `TripRequested` | Two dispatch sessions | `dsess` created with `HSETNX`; inbox table dedupes on DB side |
| Dispatch instance crashes mid-search | Trip stuck SEARCHING | Session state in Redis; offer poller is instance-agnostic; **reconciler** in trip-svc: SEARCHING > 30 s w/o live `dsess` → re-emit `TripRequested`; > 150 s → `NO_DRIVER_FOUND` |
| Trip-svc commits but outbox publish lags | Delayed downstream | Accepted — outbox guarantees eventual delivery; monitor `outbox_lag_seconds` |
| Rider double-taps "Request" | Two trips | Idempotency-Key + partial unique index (two independent layers) |

### 9.3 Payment saga (choreography)
```
TripRequested ─► payment-svc: authorize(estimate × 1.2 buffer) ─► PaymentAuthorized | PaymentFailed
   PaymentFailed ─► trip-svc cancels trip (reason PAYMENT_DECLINED) ─► dispatch releases driver
TripCompleted ─► payment-svc: capture(final_fare) ─► PaymentCaptured
   capture fails ─► retry w/ exponential backoff (3x) ─► PaymentFailed ─► trip flagged
                    PAYMENT_PENDING, reconciliation job, dunning (out of scope)
TripCancelled ─► payment-svc: void auth OR capture cancellation fee
```
- PSP calls idempotent: `idempotency_key = tripId + ":" + operation`.
- Mock PSP configurable to inject latency, timeouts, and **"succeeded but timed out"** (the nasty real-world case →
  reconciliation job queries PSP to resolve).

---

## 10. Reliability patterns

| Pattern | Where | Tool |
|---|---|---|
| Transactional outbox | trip-svc, payment-svc | Polling publisher w/ `FOR UPDATE SKIP LOCKED` (v1) → **Debezium CDC** (v2) |
| Idempotent consumer (inbox) | All DB-backed consumers | `processed_events` insert in same TX as effect |
| Idempotency keys | `POST /rides`, accept, payments | Header + table + Redis fast path |
| Retries + DLT | All Kafka consumers | Spring Kafka `DefaultErrorHandler` + `DeadLetterPublishingRecoverer`, non-retryable exception classification |
| Circuit breaker / timeout / bulkhead | dispatch→trip, dispatch→OSRM | Resilience4j |
| Rate limiting | Gateway: per-user on `POST /rides`, per-IP on auth | SCG `RedisRateLimiter` (token bucket) |
| Backpressure | WS ingest | Reactor `onBackpressureDrop` for pings (latest wins), bounded Kafka producer buffer |
| Graceful degradation | OSRM down → haversine; surge missing → 1.0×; Redis down → reject new rides fast (503) rather than hang | — |
| Leader election | Sweepers, reconcilers | Redis `SET NX PX` lease with renewal (or ShedLock on Postgres) |
| Graceful shutdown | All | `server.shutdown=graceful`, Kafka consumer close, WS drain with reconnect hint |

---

## 11. Tech stack

| Layer | Choice | Rationale |
|---|---|---|
| Language | **Java 25 (LTS)** | Virtual threads, records, sealed types, pattern matching |
| Framework | **Spring Boot 4.2.x**, Spring Framework 7.1, Spring Cloud 2026.0.x | Current generation; JSpecify null-safety |
| Web | Spring MVC + **virtual threads**; **WebFlux** only for realtime-gateway & api-gateway | Simple blocking code; reactive only where connection count is the bottleneck (ADR-009) |
| Build | Gradle 9.9 (Kotlin DSL) multi-module + version catalog + convention plugins | Fast incremental builds, single repo, many deployables |
| DB | PostgreSQL 17, Flyway, Spring Data JPA (jOOQ for complex queries) | |
| Cache / live state | Redis 8 (or Valkey), Lettuce, Lua scripts | |
| Messaging | Apache Kafka 4.4 (KRaft), Spring Kafka, **Kafka Streams** | |
| JSON | Jackson 3 (`tools.jackson`) | Boot 4 default |
| Geo | `com.uber:h3` (H3 v4), Redis GEO, OSRM (Docker) | |
| Security | Spring Security, OAuth2 Resource Server, Nimbus JOSE (RS256 + JWKS) | |
| Resilience | Resilience4j | |
| Mapping/Docs | MapStruct, springdoc-openapi | |
| Observability | Micrometer → Prometheus/Grafana; OpenTelemetry → Tempo; Loki (JSON logs) | |
| Testing | JUnit 6, AssertJ, Mockito, **Testcontainers 2**, Awaitility, WireMock, ArchUnit, jqwik, **Gatling** | |
| Containers | Jib (no Dockerfile) or Buildpacks | |
| Runtime | Docker Compose (local) → **k3d/kind + Helm** → **KEDA** (autoscale on Kafka lag) | |
| CI | GitHub Actions | |

---

## 12. Repository structure

```
ride-dispatch/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle/libs.versions.toml
├── build-logic/                       # convention plugins (java, spring, test, jib)
├── platform/
│   ├── common-domain/                 # Money, GeoPoint, UUIDv7 ids, VehicleType (no Spring)
│   ├── common-events/                 # Envelope, event records, topic constants
│   ├── common-web/                    # ProblemDetail handler, idempotency filter, security utils
│   ├── common-messaging/              # Outbox entity+relay, inbox, tracing headers, DLT config  (Phase 3)
│   └── common-test/                   # Testcontainers configs, fixtures
├── services/
│   ├── api-gateway/
│   ├── user-service/
│   ├── realtime-gateway/
│   ├── location-service/
│   ├── dispatch-service/
│   ├── trip-service/
│   ├── pricing-service/
│   └── payment-service/
├── simulator/
├── load-tests/                        # Gatling simulations (Java DSL)
├── infra/
│   ├── docker-compose.yml             # pg, redis, kafka, kafka-ui, prometheus, grafana (+tempo, loki, osrm later)
│   ├── grafana/
│   ├── prometheus/
│   └── helm/ride-dispatch/            # umbrella chart (Phase 9)
├── docs/
│   ├── PLAN.md                        # this file
│   ├── architecture.md                # C4 diagrams
│   ├── adr/
│   ├── runbooks/
│   └── BENCHMARKS.md
└── .github/workflows/ci.yml
```

**Inside every service — hexagonal (ports & adapters):**
```
trip-service/src/main/java/com/ridedispatch/trip/
├── domain/                   # Trip, TripStatus, policies — NO Spring imports
├── application/              # use cases: RequestRide, AssignDriver, CancelTrip; port interfaces
├── adapter/in/web/           # controllers, DTOs, mappers
├── adapter/in/messaging/     # Kafka listeners
├── adapter/out/persistence/  # JPA entities, repositories
├── adapter/out/messaging/    # outbox writer
└── config/
```
**ArchUnit** enforces it in CI: `domain` must not depend on Spring/adapters; adapters must not call each other.

---

## 13. Testing strategy

| Level | What | Tooling | Example |
|---|---|---|---|
| Unit | Domain logic, ranking, surge math, state machine | JUnit, AssertJ | `SEARCHING → IN_PROGRESS` throws |
| Property | State machine invariants, ranking monotonicity | jqwik | 10k random event sequences never violate invariants |
| Lua scripts | Every Redis script incl. races | Testcontainers Redis + concurrent executors | 200 threads reserve 1 driver → exactly 1 succeeds |
| Integration | Each service w/ real infra | Testcontainers (PG, Kafka, Redis), `@SpringBootTest` | Outbox row → message on topic |
| Contract | dispatch↔trip REST, event schemas | Spring Cloud Contract / JSON schema tests | Producer change breaks consumer build |
| Architecture | Layering rules | ArchUnit | |
| **E2E** | Full system in Compose | JUnit + Awaitility + REST/WS clients | Rider requests → sim driver accepts → complete → payment captured |
| **Concurrency (showcase)** | 1,000 riders + 300 drivers in one area, all at once | Gatling / custom harness | **Assert: zero drivers with >1 active trip, zero riders with >1, all trips terminal-or-valid** |
| Chaos | Network faults, crashes | Toxiproxy (Testcontainers), `docker kill` | Kill dispatch mid-search → trip still completes or `NO_DRIVER_FOUND`, never stuck |
| Load | Throughput & latency | Gatling | 12.5k pings/s + 120 req/s, record p50/p95/p99 |

Coverage target: ≥ 80% on `domain` + `application`; don't chase coverage on adapters.
Tests needing Docker are annotated `@Testcontainers(disabledWithoutDocker = true)` so the build stays green on
machines without Docker; CI (GitHub-hosted runners have Docker) always runs them.

---

## 14. Observability

**Golden signals per service** (Micrometer → Prometheus) + **business metrics**:

| Metric | Type | Why |
|---|---|---|
| `dispatch_time_to_first_offer_seconds` | histogram | SLO |
| `dispatch_time_to_match_seconds` | histogram | Product KPI |
| `dispatch_match_rate` (matched/requested) | gauge | Supply health |
| `offer_acceptance_ratio` | gauge | Driver behavior |
| `dispatch_radius_expansions_total` | counter | Supply shortage signal |
| `location_ingest_lag_seconds` | histogram | Freshness SLO |
| `kafka_consumer_lag` (per group) | gauge | Scaling trigger (KEDA) |
| `drivers_available{city,type}` | gauge | Supply |
| `stale_drivers_swept_total` | counter | Client health |
| `outbox_unpublished_rows`, `outbox_lag_seconds` | gauge | Event pipeline health |
| `ws_active_connections` | gauge | Gateway capacity |
| `trips_stuck_searching` | gauge | **Alert** |

- **Tracing:** OpenTelemetry; `traceparent` propagated over HTTP **and Kafka headers** → one trace from rider
  request → outbox → Kafka → dispatch → Redis → driver accept.
- **Logs:** JSON, with `traceId`, `tripId`, `driverId` in MDC → Loki; jump trace → logs.
- **Dashboards:** Dispatch Overview, Location Pipeline, Kafka, JVM (virtual threads, GC), Postgres.
- **Alerts:** SLO burn-rate on time-to-first-offer; consumer lag > 30 s; stuck trips > 0 for 2 min; DLT msgs > 0.
- **Runbooks** for every alert in `docs/runbooks/`.

---

## 15. Deployment & DevOps

- **Local:** `docker compose -f infra/docker-compose.yml up -d` → infra; services from IDE or Gradle `bootRun`.
  - ⚠️ **WSL2:** Kafka + PG + Redis + Grafana stack + 8 JVMs needs memory. Set `memory=12GB` (or more) in
    `%UserProfile%\.wslconfig`, cap JVM heaps (`-Xmx256m` for most services), single Kafka broker locally,
    observability stack behind a Compose profile.
- **CI (GitHub Actions):** build → unit → integration (Testcontainers) → ArchUnit → Jib image → push GHCR →
  nightly E2E + load smoke.
- **Kubernetes (k3d locally):** Helm umbrella chart; readiness/liveness via Actuator; PodDisruptionBudgets;
  **HPA** on CPU for gateways; **KEDA** on Kafka lag for location/dispatch.
- **Config:** Spring profiles `local | docker | k8s`; secrets via env/K8s Secrets; 12-factor.
- **Release safety:** Flyway migrations backward-compatible (expand → migrate → contract); rolling deploys.

---

## 16. Phased roadmap

Estimates assume **~10–15 hrs/week, ~16 weeks**. Every phase ends with: **working demo + updated README + ADRs
written.** Observability starts in Phase 0, not Phase 7.

### Phase 0 — Foundations (week 1)
- Gradle multi-module, convention plugins, version catalog.
- `infra/docker-compose.yml`: Postgres, Redis, Kafka (KRaft), Kafka UI, Prometheus, Grafana.
- `common-domain` (GeoPoint, Money, UUIDv7), `common-events` (envelope, topics), `common-web` (Problem Details,
  error codes), `common-test` (Testcontainers configs).
- GitHub Actions CI; ADR template; C4 context diagram.
- **DoD:** `./gradlew build` green in CI; `docker compose up` brings infra healthy; ADR-001 written.

### Phase 1 — Walking skeleton (weeks 2–3)
- **user-service:** signup/login, BCrypt, RS256 JWT, JWKS endpoint, refresh tokens.
- **api-gateway:** routes + JWT validation via JWKS.
- **trip-service:** Trip aggregate + state machine + Flyway schema + partial unique indexes + `POST /rides`
  (no dispatch yet) + `GET` + history w/ cursor pagination.
- Idempotency-Key filter; Actuator + Prometheus metrics.
- **DoD:** Rider can sign up, log in, create a ride, get 409 on second active ride; state machine property-tested;
  integration tests on Testcontainers.

### Phase 2 — Location pipeline (weeks 3–4)
- **realtime-gateway:** WebFlux WS, JWT handshake, publish pings to Kafka.
- **location-service:** batch consumer, `UPDATE_LOCATION` Lua, availability endpoint, stale sweeper w/ leader lease.
- **simulator v1:** N drivers (virtual threads) random-walking in a city bounding box.
- Grafana "Location Pipeline" dashboard.
- **DoD:** 5k simulated drivers; `GEOSEARCH` returns correct nearby drivers; disconnected drivers vanish ≤ 30 s;
  ingest lag p99 < 2 s locally.

### Phase 3 — Dispatch core ⭐ (weeks 5–7) — *the heart of the project*
- Transactional outbox in trip-service (polling relay, `SKIP LOCKED`), inbox table.
- **dispatch-service:** consume `TripRequested` → session → search → rank (haversine) → `RESERVE_DRIVER` → offer → push.
- Accept/decline endpoints, `ACCEPT_OFFER` Lua, sync `assign` call to trip-service w/ Resilience4j.
- Offer expiry ZSET poller, radius expansion, `NO_DRIVER_FOUND`.
- Release paths for every failure branch; stuck-trip reconciler.
- **simulator v2:** riders requesting rides (Poisson); drivers auto-accept with probability p after random delay.
- **DoD:** End-to-end request→assign works; **concurrency test passes (1,000 riders / 300 drivers, zero double
  assignments)**; every race in §9.2 has a test; ADR-002/005/007/008 written.

### Phase 4 — Trip lifecycle & live tracking (week 8)
- arrived / start (OTP) / complete; final fare calc.
- Rider cancel (fee rule), driver cancel (→ SEARCHING, re-dispatch).
- Live driver location → rider (throttled); connection registry + Redis pub/sub per node.
- Minimal web page (Leaflet + WS) showing drivers & trips moving — great demo.
- **DoD:** Full trip lifecycle E2E; map shows live movement.

### Phase 5 — Pricing & surge (weeks 9–10)
- **pricing-service:** fare model, signed quotes, quote verification in trip-service.
- Kafka Streams surge topology w/ H3 res 8, hopping windows, EMA smoothing, neighbor spreading.
- Simulator "rush hour" scenario concentrating demand.
- **DoD:** Surge rises in a hotspot within ~2 min and decays after; tampered quote rejected; topology tested with
  `TopologyTestDriver`.

### Phase 6 — Payments saga (week 11)
- **payment-service:** authorize/capture/void via mock PSP with fault injection.
- Saga choreography, DLTs, reconciliation job for unknown-outcome calls.
- **DoD:** No double charge under redelivery & "succeeded-but-timed-out" (proven by test); failed auth cancels
  trip and releases driver.

### Phase 7 — Observability & resilience hardening (week 12)
- OpenTelemetry tracing across HTTP + Kafka; Tempo + Loki.
- SLO dashboards, alert rules, runbooks.
- Chaos suite: Toxiproxy latency on Redis, kill dispatch, partition Kafka, PG restart.
- **DoD:** One trace shows a ride from request to assignment across 4 services; chaos tests pass with no stuck
  trips and no invariant violations.

### Phase 8 — Scale & performance (weeks 13–14)
- Gatling: 12.5k pings/s + 120 rides/s; profile with JFR / async-profiler.
- Tune: Redis pipelining, Kafka `linger.ms`/batch size, HikariCP sizing, partition counts.
- Shard by city (multiple cities, hash-tagged keys); optional Redis Cluster test.
- **Stretch:** batched Hungarian matching; compare avg pickup ETA vs greedy in BENCHMARKS.md.
- Optional: OSRM ETA, Debezium CDC outbox.
- **DoD:** `BENCHMARKS.md` with hardware, throughput, p50/p95/p99 before/after each optimization.

### Phase 9 — Deploy & polish (weeks 15–16)
- Helm charts, k3d cluster, KEDA autoscaling on lag, rolling deploys.
- README: problem, architecture diagram, design decisions, how to run, benchmarks, demo GIF.
- **DoD:** One command spins up the cluster; scaling dispatch from 1→4 pods under load visibly drains lag.

> **MVP cut** if time-constrained: Phases 0–4 + basic metrics = already a strong project. Phases 5–9 add depth.

### 16.1 Progress

| Phase | Status | Verified by |
|---|---|---|
| 0 | ✅ Complete | Build + 80 tests incl. Testcontainers; Compose stack checked end to end (health, topics/retention, DB role isolation, localhost-only ports, Grafana→Prometheus) |
| 1 | ✅ Complete | 220+ tests (unit, property-based, ArchUnit, Testcontainers integration, gateway with stub backends); `scripts/smoke-phase1.sh` — 17 end-to-end checks through the gateway against real services and infrastructure |
| 2 | ✅ Complete | 279 tests; 5,000-driver simulation (no ramp-up) — 1,250 pings/s, ingest lag p99 9.5 ms, vanished drivers hidden in 26 s, Grafana dashboard verified — see [BENCHMARKS.md](BENCHMARKS.md) |
| 3 | ✅ Complete | 335 tests incl. the 1,000 × 300 concurrency showcase (mutation-checked); 4 full-system runs, every one consistent between trips_db and Redis; time-to-first-offer p99 0.71 s with supply ≥ demand — see [BENCHMARKS.md](BENCHMARKS.md) |
| 4 | ✅ Complete | 371 tests (start-code lockout, fees, re-dispatch, release-on-completion, idle-close race — mutation-checked where it matters; V3 migration tested on populated data); 300 trips completed end to end by simulator v3 with 0 client errors, consistent; `DRIVER_LOCATION` to the rider p50 13 ms / p99 17 ms; ops map snapshots verified moving — see [BENCHMARKS.md](BENCHMARKS.md) |
| 5 | ✅ Complete | 411 tests (quote tamper property test, TopologyTestDriver with a controlled clock — mutation-checked, full Kafka+Redis surge pipeline, V4 migration on populated data); rush-hour run: surge first rises 30 s after demand concentrates, peaks at the 3.00 cap, back to 1.00 6¼ min after; control point stays ≤ 1.28 during the rush; tampered quote rejected end to end — see [BENCHMARKS.md](BENCHMARKS.md) |
| 6 | ✅ Complete | 451 tests (saga property test over 400 scenarios with crashes/faults/redelivery against the provider's ledger — mutation-checked; integration: succeeded-but-timed-out capture and hold reconciled, 5 competing workers → one call per operation; failed hold cancels the trip and releases the driver); faulty-provider run: 216/216 captures exact, 11 timeouts-after-success reconciled, provider ledger = payments_db — see [BENCHMARKS.md](BENCHMARKS.md) |
| 7 | ✅ Complete | 465 tests (span continuation and links against the OTel SDK; trace through the outbox end to end; log bridge ordering — mutation-checked; breaker; rate limits with and without Redis); promtool tests for all 10 alerts, each with a runbook; one ride = one trace of 18 spans across 5 services, its logs in Loki; chaos suite under load (Redis +150 ms, `kill -9` dispatch, Kafka outage, PostgreSQL restart): 234 rides, 0 errors, dispatch and payment checks consistent — see [BENCHMARKS.md](BENCHMARKS.md) |

### 16.2 Implementation log

Where the implementation deliberately differs from the plan above, and why. (The plan is kept as written; this log
is the delta.)

**Phase 1**
- **Persistence:** plain SQL via `JdbcClient` instead of Spring Data JPA → [ADR-0013](adr/0013-plain-sql-with-jdbcclient.md).
- **Idempotency:** enforced in the trip's own transaction (key + trip commit atomically) instead of a generic
  response-caching filter; keys scoped per rider → [ADR-0014](adr/0014-idempotent-ride-requests.md).
- **Trips schema (§5.1):** added `currency` (money needs a currency) and `arrived_at`; `trip_transitions.reason`
  instead of a `metadata` JSONB. Deferred to their phases as new migrations: `quote_id` (5), `pickup_h3` (5),
  `start_otp_hash` (4). The outbox and inbox tables arrive with Phase 3.
- **History pagination:** keyset on the UUIDv7 `id` alone (time-ordered, compared bytewise by PostgreSQL) instead of
  `(created_at, id)`; cursors are opaque and versioned.
- **Rider cancel** shipped in Phase 1 (planned for 4): without it an active ride would block a rider forever.
- **Interim pricing:** a fare card per city and vehicle type in trip-service until pricing-service (Phase 5).
- **Gateway rate limiting** moved to Phase 7 (hardening): it is not needed for Phase 1 correctness and wants Redis plus
  per-user keys resolved from the JWT.
- **New platform modules:** `common-jwt` (validation rules + test fixtures with no web-stack dependency, shared by the
  servlet services and the reactive gateway) and `common-security` (servlet resource server auto-configuration).
- **Token issuer** is URL-shaped (`https://user-service.ride-dispatch.internal`): Spring's `Jwt#getIssuer()` converts
  `iss` to a URL and throws for plain strings.

**Phase 2**
- **Vehicle type comes from the token:** drivers register a vehicle at signup (user-service `vehicles` table) and
  their access token carries `vehicle_type`; location-service never trusts the app for the vehicle class.
- **One city per shift:** the city is resolved from the go-online location and recorded in a global `shift:<id>` key
  (routing for pings); pings outside the service area keep tracking the driver but remove them from matching.
- **Pings are telemetry, not domain events:** `DriverLocationPing` is a small flat record, not wrapped in the
  `EventEnvelope`; the producer uses acks=1 and drops (counts) pings during Kafka trouble instead of stalling drivers.
- **realtime-gateway is its own edge (port 8083)**, not routed through api-gateway; tokens may come as
  `?access_token=` for browsers. Sockets close at token expiry (4001); clients refresh and reconnect.
- **Rider map endpoint** (`GET /api/v1/drivers/nearby`) added: rounded positions, no driver identities.
- **Pipelining deferred** to Phase 8 (one script call per ping today) so the optimization can be measured.
- **Bounded concurrency added** after the first 5,000-driver run failed: load shedding in every servlet service,
  fixed connection pool per downstream service at the gateway, client backoff with jitter →
  [ADR-0015](adr/0015-bounded-concurrency-load-shedding.md), [BENCHMARKS.md](BENCHMARKS.md).
- **Hide-time bound corrected:** worst case is stale threshold + sweep delay + sweep duration (measured 26 s), not 25 s.

**Phase 3**
- **Shared live-state module:** location-service and dispatch-service both change driver state, so the key schema and
  every Lua script live in `platform/driver-state` (one place for the invariants) instead of dispatch calling
  location-service for each reservation.
- **Service identity added** (not in the plan): OAuth2 client credentials in user-service, DISPATCHER role,
  `/internal/**` unrouted → [ADR-0016](adr/0016-service-identity-client-credentials.md).
- **No Resilience4j yet:** trip-service calls use few bounded retries with exact semantics (409 final, exhausted =
  unknown); a circuit breaker moves to Phase 7.
- **Offer push** uses broadcast consumption (every realtime node reads all notifications) plus a pull endpoint
  (`GET /api/v1/offers/current`); per-node routing is a Phase 8 optimization.
- **Dispatch scheduling** with visibility-lease due queues and per-session locks →
  [ADR-0017](adr/0017-crash-safe-dispatch-scheduling.md); trip-service reconciler as the final safety net.
- **Contention-aware search** and **drained pollers** added after the first full-system run ([BENCHMARKS.md](BENCHMARKS.md)).
- **dispatch-service runs on port 8086** (8085 is Kafka UI).

**Phase 4**
- **Start code (OTP):** 4 digits from `SecureRandom`, issued by trip-service at assignment and shown only in the
  rider's `GET /rides/{id}` (never in events or pushes). Compared in constant time; wrong attempts are persisted and
  the start locks after 5 (the driver must then cancel; a support override is future work). Re-dispatch issues a new code.
- **Cancellation fee:** free for 2 minutes after assignment, then the city's flat fee (blr: ₹50). Recorded on the
  trip; collecting it is the payment saga's job (Phase 6). A driver cancelling *after* arrival ends the ride as a
  no-show with no fee yet (also Phase 6).
- **Final fare** = fare card over the straight-line distance pickup → *actual* end point × 1.35 road factor, times
  the trip's surge. No route recording yet (odometer/OSRM: Phase 8).
- **Live location to the rider** without the planned "connection registry + Redis pub/sub per node": the rider id
  lives in the driver's live state and comes back from the ping script, and pushes reuse the Kafka broadcast that
  already carries offers → [ADR-0018](adr/0018-rider-realtime-updates.md). No extra throttle: pings are already
  ≥ 1 s apart per connection (realtime-gateway) and ~4 s in practice.
- **Rider status pushes** come from `trip.events.v1` consumed by realtime-gateway (allow-listed `TRIP_UPDATE`), not
  from trip-service writing notifications (ADR-0018).
- **The map is an operations view** (new OPERATOR role, provisioned, never self-signup) that polls a 1-s shared
  snapshot every 2 s, instead of a public page over WebSocket. The snapshot is one SCAN + pipelined HGETALL per city
  per second however many operators watch; bandwidth (~170 B per driver per poll) would need deltas or compression at
  larger fleets.
- **Simulator v3** drives full trips (and the unhappy paths: hand-backs, wrong codes, no-shows, rider cancels) and
  drains in-flight rides at the end.

**Phase 5**
- **Quote token** is a small `q1.<keyId>.<payload>.<HMAC-SHA256>` format instead of a JWT (no algorithm negotiation, cannot
  be confused with an access token), with key ids for rotation → [ADR-0012](adr/0012-hmac-signed-quotes.md).
  `POST /rides` body is `{quote}` (the plan's `{quoteId, signature}` merged into one opaque token).
- **The quote carries the full rate card**, and the trip stores it (`fare_base`, `fare_per_km`, `fare_minimum`,
  `road_factor`): the final fare uses the quoted rates and surge over the actual distance. Rates and the road
  factor left trip-service; V4 backfilled the cards that were in effect onto older trips.
- **Surge partitions by city, not by H3 cell**: neighbour spreading needs a whole city in one task. It is a
  Processor-API processor with **wall-clock punctuation**, because a DSL windowed count never decays in a quiet cell
  → [ADR-0019](adr/0019-surge-topology-per-city.md).
- **Supply** is sampled from the dispatch GEO index (available, fresh, in-area drivers) every 15 s on one instance
  (Redis lease) into a new topic `surge.supply.v1`, instead of being derived from location pings (pings carry no
  status). One multiplier per cell for all vehicle types.
- **Surge read path:** Redis `surge:{city}:<cell>` with a TTL, refreshed by republishing every interval. Values older
  than the TTL are ignored, so a stopped topology or a replayed topic cannot leave stale surge behind.
- **ETA** in the quote = nearest available driver of that type × road factor / 6 m/s (no routing yet).

**Phase 6**
- **Consumers record intents, a worker calls the provider** instead of calling the provider from the event consumer:
  leasing (`SKIP LOCKED`), no transaction during the call, reconciliation by idempotency key for unknown outcomes →
  [ADR-0020](adr/0020-payment-intents-worker-reconciliation.md). Retries are exponential up to 30 s; an operation is
  given up only after 8 attempts that certainly did not execute; unknown outcomes are reconciled until known.
- **Capture above the hold:** capture the hold and record the shortfall (no incremental authorization; dunning out
  of scope). Hold = estimate × 1.20 as planned.
- **A failed hold cancels the trip only before it starts** (SYSTEM, no fee); a ride under way is settled afterwards.
  "Trip flagged PAYMENT_PENDING" became a forward-only `payment_status` projection on the trip.
- **The mock provider is a separate, framework-free process** (JDK HTTP server) whose ledger the property test drives
  in-process. It is idempotent per key, supports lookups, and has scripted or probabilistic faults including
  timeout-after-success.
- **The outbox moved to `platform/outbox`**, shared by trip and payment services.
- payment-service's consumer group starts at the **latest** offset: a newly deployed payment service must not
  authorize and capture a week of historical trips.

**Phase 7**
- **Tracing across persisted work:** the outbox row, the dispatch session and the accept's span link carry the trace
  where automatic instrumentation cannot → [ADR-0021](adr/0021-tracing-across-persisted-work.md). Tempo 2.10 (not 3.x:
  a new architecture, not needed for one node) and Loki 3.7 via OTLP; export only when `RD_OTLP_*` is set.
- **Circuit breaker** (Resilience4j core, no Spring integration — its Spring Boot module targets Boot 3) on
  dispatch → trip-service only: the other synchronous call, payment → provider, already has a stricter model
  (intents, leases, reconciliation).
- **Gateway rate limiting** (deferred from Phase 1): per rider on ride requests and quotes, per client address on
  auth; fails open; Redis excluded from the gateway's health.
- **Alerts are unit-tested** with `promtool test rules` in CI, each with a runbook. Kafka consumer lag uses the
  client's own `records-lag-max` (no lag exporter).
- **Chaos with Toxiproxy (Redis latency), `kill -9`, `docker pause` (Kafka) and `docker restart` (Postgres)**, driven by
  `scripts/chaos_suite.py` under simulator load. A Kafka partition via Toxiproxy needs advertised-listener rewriting,
  so pausing the broker models the same outage.

**Gotchas found by tests (worth knowing)**
- JDK `Instant.now()` has nanosecond resolution, PostgreSQL `timestamptz` microseconds, and pgjdbc rounds half-up: a
  stored expiry could land 0.5 µs after the computed one, making a boundary test fail intermittently. Fix: application
  clocks tick in whole microseconds (`Clocks.microsecondUtc()`).
- `JdbcClient#paramSource(...)` replaces, rather than merges with, values passed via `param(...)`.
- Spring Boot `@ServiceConnection` on a `@Bean` `GenericContainer` cannot infer the service from the image name; Redis
  needs `name = "redis"`.
- Spring Security 7 advertises RFC 9728 protected-resource metadata in `WWW-Authenticate`; its default claims
  mTLS-bound token support, which we corrected to `false`.
- Spring Cloud Gateway only adds `X-Forwarded-*` headers for requests from `trusted-proxies` (CVE-2025-41235 hardening).
- Kafka KRaft `CLUSTER_ID` must be a base64url-encoded 16-byte UUID (22 chars), or storage formatting fails on boot.
- A long-lived Gradle daemon keeps the Unix groups it started with: after joining the `docker` group, run `./gradlew --stop`.
- Virtual threads remove the thread pool's implicit concurrency limit: 5,000 concurrent requests OOM'd a 384 MB service.
  Bound concurrency explicitly (ADR-0015).
- Spring Cloud Gateway's default HTTP client pool is `elastic` (unbounded).
- `String.format("%.1f", 359.97)` is `"360.0"` — round before range-limiting values that go on the wire.
- ArchUnit fails rules that match no classes (`failOnEmptyShould`) — it caught a copied rule pointing at a package
  the service doesn't have.
- **An unanchored `.gitignore` entry `out/` silently excluded every hexagonal `adapter/out/` package from git** for two
  phases; local builds passed because the files existed on disk. Found when a `git rm` failed; fixed, history
  verified with a fresh clone, and `scripts/check-ignored-sources.sh` now runs in CI.
- Spring Kafka 4's `DeadLetterPublishingRecoverer` publishes to `<topic>-dlt`, not `<topic>.DLT`; with broker
  auto-creation off, the default would block a partition forever on a poison event. Set the destination explicitly.
- Kafka producers reject `delivery.timeout.ms < linger.ms + request.timeout.ms` at construction time.
- Generating an idempotency key *inside* a retry lambda gives every retry a new key — exactly what idempotency keys
  exist to prevent.
- Check what a test actually exercises before trusting a green run: the system showcase did not catch a single-layer
  reservation bug because two other layers still protected it (the unit race test did).
- Reactor's `timeout()` on a WebSocket `receive()` cancels the inbound stream, and Reactor Netty answers that by
  closing the connection itself (status 1005) — racing the intended 4002 close. Invisible with one socket; 20 idle
  sockets lost the race every run. Use a watchdog that closes first (realtime-gateway `UserSocketHandler`).
- A property test asserting "a refused command changes nothing" correctly failed on wrong start codes, which must
  persist a failure count. The model now states that exact side effect; the repository's "nothing to save" shortcut
  (no new transitions → skip the UPDATE) had to go for the same reason.
- An ops query must not trust a deleted-in-between key: SCAN then HGETALL sees drivers that went offline in between —
  empty hashes are skipped.
- Kafka Streams 4 renamed `default.deserialization.exception.handler` to `deserialization.exception.handler`; the old
  key still works only while the new one is unset — use the new one.
- `BigDecimal.setScale(2, UNNECESSARY)` throws `ArithmeticException`, not `IllegalArgumentException`: validate scale
  explicitly at domain boundaries (a test caught it leaking out of `FareCard`).
- Base64 has spare bits in the last character of a 32-byte MAC: compare the canonical *encoded* MAC, or two different
  token strings verify (the single-character-tamper property test is what makes this visible).
- Idempotent replay must be checked before validating time-limited inputs: otherwise a retry of a request that
  succeeded fails with "quote expired".
- **`new Random(base + index)` gives correlated first draws** (seeds 0..5 all start near 0.4609). For three phases
  every simulated rider's first "random" gap was the same, and driver start positions covered part of the area. It
  was found because a surge experiment showed demand arriving in a 5-second burst. Derive per-entity seeds with a
  mixing function (SplitMix64); `SeedsTest` checks the first draws with a chi-square test.
- **An auto-configuration's `@ConditionalOnBean` is only as good as its ordering:** the OpenTelemetry log bridge was
  silently never installed because its condition ran before the SDK's auto-configuration. Logs simply did not reach
  Loki. Now it installs from an `ObjectProvider` after all singletons, and a context-runner test (failing on the old
  code) guards it.
- **A span link must point at the stored span itself**, not at a new child of the extracted context (the first version
  linked to a span that never existed in the ride's trace; a test caught it).
- OpenTelemetry sets W3C trace flags `03` (sampled + level-2 "random trace id"), not only `01`.
- **Adding a store to a service adds its health indicator:** reactive Redis for rate limiting made the gateway report
  DOWN when Redis was unreachable — an outage of a fail-open feature would have taken the API out of rotation.
- A green test can depend on the developer's machine: the gateway tests without Redis passed only because the
  Compose Redis was running; re-running them with Redis unreachable exposed the health problem above.

---

## 17. Architecture Decision Records

| ADR | Decision | Alternatives rejected |
|---|---|---|
| 001 | Microservices in a monorepo, built incrementally | Modular monolith (valid — discuss!), polyrepo |
| 002 | Redis GEO for live driver index | PostGIS, in-memory quadtree, Elasticsearch geo |
| 003 | H3 for surge cells | Geohash (uneven cells, edge distortion), S2 |
| 004 | Kafka as event backbone | RabbitMQ (weaker replay/ordering-per-key), Redis Streams |
| 005 | Transactional outbox (polling → Debezium) | Dual writes (unsafe), XA |
| 006 | Hand-rolled state machine | Spring Statemachine |
| 007 | Sync for commands, async for facts | Fully async (worse driver UX on accept), fully sync (coupling) |
| 008 | Lua-based driver reservation | Redisson RLock, `SELECT FOR UPDATE` |
| 009 | MVC + virtual threads; WebFlux only for gateways | All-reactive (complexity), all-MVC (WS scaling) |
| 010 | Database per service | Shared DB |
| 011 | Self-issued RS256 JWT + JWKS | Keycloak (valid, heavier), opaque tokens + introspection |
| 012 | HMAC-signed quotes | Sync quote lookup to pricing |

---

## 18. Risks & mitigations

| Risk | Mitigation |
|---|---|
| Over-scoping → burnout | Strict phase gates; MVP cut defined; add services only when a phase needs them |
| Local resource exhaustion (WSL2) | `.wslconfig` memory, small heaps, single broker, Compose profiles (observability only when needed) |
| Distributed bugs hard to debug | Tracing + MDC from day one; deterministic simulator seeds for reproducibility |
| Flaky async tests | Awaitility (never `Thread.sleep`), injectable `Clock` for timeouts |
| Design drift | ADRs + ArchUnit rules enforced in CI |

---

## 19. Interview talking points
1. "How do you prevent double-booking a driver?" → Lua reservation + optimistic locking + partial unique index (defense in depth).
2. "How do you handle 12k writes/s of location?" → Kafka buffering, batched pipelined Redis writes, why not Postgres.
3. "What if a dispatch node dies mid-search?" → externalized session state, ZSET timeout poller, reconciler.
4. "How do you guarantee events are published?" → outbox + inbox, at-least-once + idempotent consumers.
5. "How does surge work?" → Kafka Streams windows over H3 cells, smoothing, neighbor spreading.
6. "Greedy vs global matching?" → Hungarian algorithm tradeoffs, with your own benchmark numbers.
7. "How do you scale WebSockets?" → connection registry + per-node pub/sub, reactive gateway, drain on deploy.
