# Architecture

Living overview of the system using the [C4 model](https://c4model.com). Details and rationale: [PLAN.md](PLAN.md)
and the [ADRs](adr/). Diagrams are Mermaid so they render on GitHub and stay diff-able.

## Level 1 — System context

```mermaid
flowchart LR
    rider([Rider<br/><i>mobile app / simulator</i>])
    driver([Driver<br/><i>mobile app / simulator</i>])
    ops([Operator<br/><i>dashboards</i>])
    rd[["Ride Dispatch Platform<br/>matches riders with nearby drivers<br/>in real time and runs the trip lifecycle"]]
    psp[(Payment provider<br/><i>mocked</i>)]
    osrm[(OSRM routing<br/><i>optional, Phase 8</i>)]

    rider -- "quotes, ride requests, live tracking<br/>(HTTPS + WebSocket)" --> rd
    driver -- "location pings, offers, trip actions<br/>(WebSocket + HTTPS)" --> rd
    ops -- "live operations map, metrics, traces, logs" --> rd
    rd -- "authorize / capture / void" --> psp
    rd -- "road ETAs" --> osrm
```

## Level 2 — Containers

```mermaid
flowchart TB
    subgraph clients[Clients]
        rapp([Rider app])
        dapp([Driver app])
    end

    subgraph edge[Edge]
        gw["api-gateway<br/><i>Spring Cloud Gateway</i><br/>JWT, rate limiting"]
        rt["realtime-gateway<br/><i>WebFlux WebSocket</i><br/>ping ingest, push fan-out"]
    end

    subgraph core[Core services]
        user["user-service<br/>auth, riders, drivers"]
        trip["trip-service<br/>trip state machine<br/><b>source of truth</b>"]
        disp["dispatch-service<br/>matching, offers, timeouts"]
        loc["location-service<br/>live driver index"]
        price["pricing-service<br/>quotes, surge (Kafka Streams)"]
        pay["payment-service<br/>payment saga"]
    end

    subgraph data[Data]
        pgu[(users_db)]
        pgt[(trips_db)]
        pgp[(payments_db)]
        redis[(Redis<br/>GEO, driver state,<br/>offers, surge)]
        kafka{{Kafka<br/>event backbone}}
    end

    rapp -->|REST| gw
    dapp -->|REST| gw
    rapp <-->|WS| rt
    dapp <-->|WS| rt

    gw --> user & trip & disp & price
    rt -->|driver.location.v1| kafka
    kafka -->|notifications.v1| rt

    user --> pgu
    trip --> pgt
    pay --> pgp
    loc --> redis
    disp --> redis
    price --> redis

    trip -->|outbox → trip.events.v1| kafka
    kafka --> loc & disp & price & pay
    disp -->|"assign (sync command)"| trip
    disp -->|dispatch.events.v1| kafka
    pay -->|payment.events.v1| kafka
```

## Implementation status

| Building block | Phase | Status |
|---|---|---|
| Build system, conventions, CI | 0 | ✅ Done |
| `common-domain`, `common-events`, `common-web`, `common-test` | 0 | ✅ Done |
| Local infra (Postgres, Redis, Kafka, Kafka UI, Prometheus, Grafana) | 0 | ✅ Done (verified end to end) |
| `common-jwt`, `common-security` (JWT validation in every service) | 1 | ✅ Done |
| user-service (accounts, RS256 tokens, rotating refresh tokens, JWKS) | 1 | ✅ Done |
| trip-service (state machine, idempotent requests, history) | 1 | ✅ Done |
| api-gateway (routing, edge JWT check, edge Problem Details) | 1 | ✅ Done |
| realtime-gateway, location-service, simulator, Location Pipeline dashboard | 2 | ✅ Done (5,000-driver run, see BENCHMARKS.md) |
| Load shedding (services) + bulkheads (gateway) | 2 | ✅ Done (ADR-0015) |
| driver-state module, transactional outbox, service identity | 3 | ✅ Done |
| dispatch-service (matching, offers, assignment) + offer push | 3 | ✅ Done (1,000 × 300 showcase; full-system runs consistent) |
| Trip lifecycle (arrive / start code / complete, fees, driver hand-back → re-dispatch) | 4 | ✅ Done |
| Rider push (`/ws/rider`: `TRIP_UPDATE` from trip events, `DRIVER_LOCATION` from ping forwarding), OPERATOR role + live map | 4 | ✅ Done (ADR-0018) |
| pricing-service: signed quotes (ADR-0012), quote-only ride requests, locked rate cards | 5 | ✅ Done |
| Surge: H3 cells (ADR-0003), per-city Kafka Streams processor, supply sampling, Redis read path (ADR-0019) | 5 | ✅ Done |
| payment-service (intents, leasing worker, reconciliation — ADR-0020), mock provider, shared outbox; failed hold cancels the trip | 6 | ✅ Done |
| Tracing and log export (OTel → Tempo, Loki), trace context through the outbox, dispatch sessions and span links | 7 | ✅ Done (ADR-0021) |
| SLO burn-rate alerts (promtool-tested) with runbooks, dashboards, Kafka dead-letter metrics | 7 | ✅ Done |
| Circuit breaker (dispatch → trip-service), gateway rate limiting | 7 | ✅ Done |
| Chaos suite (Toxiproxy Redis latency, kill dispatch, Kafka outage, PostgreSQL restart) | 7 | ✅ Done (see BENCHMARKS.md) |

### Request path today (Phase 1)

```mermaid
sequenceDiagram
    autonumber
    participant C as Rider app
    participant G as api-gateway :8080
    participant U as user-service :8081
    participant T as trip-service :8082
    participant P as PostgreSQL
    C->>G: POST /api/v1/auth/login
    G->>U: forward (public route)
    U->>P: verify password (bcrypt), store refresh-token hash
    U-->>C: access token (RS256, 15 min) + refresh token
    C->>G: POST /api/v1/rides (Bearer, Idempotency-Key)
    G->>G: validate JWT (keys from U's JWKS, cached)
    G->>T: forward with Authorization header
    T->>T: validate JWT again, require ROLE_RIDER
    T->>P: one TX: insert trip (unique "one active ride") + transition + idempotency key
    T-->>C: 202 Accepted, Location: /api/v1/rides/{id}
```

### Location pipeline (Phase 2)

```mermaid
sequenceDiagram
    autonumber
    participant D as Driver app
    participant R as realtime-gateway :8083
    participant K as Kafka driver.location.v1
    participant L as location-service :8084
    participant X as Redis
    D->>L: PUT /api/v1/drivers/me/availability AVAILABLE + location (via api-gateway)
    L->>X: Lua go-online: hash + GEOADD geo:{city}:TYPE + shift key
    D->>R: WebSocket /ws/driver (JWT checked at the upgrade)
    loop every ~4 s
        D->>R: {"type":"LOC", lat, lng, ...}
        R->>R: validate, throttle (1/s), stamp receivedAt
        R-)K: DriverLocationPing (key = driverId, acks=1)
    end
    K-)L: batch (≤500): newest ping per driver, drop > 20 s old
    L->>X: Lua update-location (ordering, area check, revive STALE)
    loop every 5 s (leader via Redis lease)
        L->>X: drivers silent > 20 s → Lua mark-stale (hidden from matching)
    end
```

### Dispatch (Phase 3)

```mermaid
sequenceDiagram
    autonumber
    participant T as trip-service
    participant K as Kafka trip.events.v1
    participant D as dispatch-service
    participant X as Redis (driver-state)
    participant R as realtime-gateway
    participant Dr as Driver app
    T->>T: TX: trip SEARCHING + outbox row
    T-)K: relay (advisory lock, ordered): TripRequested
    K-)D: TripRequested → session (if absent) + due now
    D->>X: GEOSEARCH ring 1 km → reserve-driver.lua (AVAILABLE→OFFERED, offer 15 s)
    D-)R: notifications.v1 OFFER (key = driver)
    R-->>Dr: {"type":"OFFER", ...}
    Dr->>D: POST /api/v1/offers/{id}/accept (via api-gateway)
    D->>X: accept-offer.lua (PENDING→ACCEPTED)
    D->>T: POST /internal/v1/trips/{id}/assignment (DISPATCHER token)
    T->>T: TX: DRIVER_ASSIGNED (+ unique "one active trip per driver") + outbox
    T-->>D: 200
    D->>X: confirm-on-trip.lua (ON_TRIP)
    D-->>Dr: 200 ASSIGNED
    Note over D,X: decline / expiry → next nearest driver; empty rings → retry; deadline → no-driver-found
```

### Trip lifecycle and live tracking (Phase 4)

```mermaid
sequenceDiagram
    autonumber
    participant Ri as Rider app
    participant Dr as Driver app
    participant T as trip-service
    participant K as Kafka
    participant D as dispatch-service
    participant L as location-service
    participant X as Redis (driver-state)
    participant R as realtime-gateway
    Note over D,X: on assignment: confirm-on-trip.lua stores tripId + riderId on the driver
    Ri->>T: GET /api/v1/rides/{id} → startCode (rider only, never in events)
    loop every ping while ON_TRIP
        Dr-)R: LOC
        R-)K: driver.location.v1
        K-)L: batch
        L->>X: update-location.lua → APPLIED:<tripId>:<riderId>
        L-)K: notifications.v1 DRIVER_LOCATION (key = rider)
        K-)R: → rider's socket
    end
    Dr->>T: POST /rides/{id}/arrived, then /start {code} (5 wrong codes → locked)
    Dr->>T: POST /rides/{id}/complete {end} → final fare from pickup → end
    T-)K: outbox → trip.events.v1 (TripDriverArrived, TripStarted, TripCompleted)
    K-)R: TRIP_UPDATE (allow-listed fields) → rider + driver sockets
    K-)D: TripCompleted → release-driver.lua (ON_TRIP → AVAILABLE, only for THIS trip)
```

### Pricing and surge (Phase 5)

```mermaid
sequenceDiagram
    autonumber
    participant Ri as Rider app
    participant P as pricing-service
    participant X as Redis
    participant T as trip-service
    participant K as Kafka
    participant S as surge topology (in pricing-service)
    Ri->>P: POST /api/v1/quotes {pickup, dropoff, type}
    P->>X: GET surge:{city}:<H3 cell of pickup> (absent = 1.00); nearest driver → ETA
    P-->>Ri: {fare, surge, quote = q1.<key>.<payload>.<HMAC>} (2 min)
    Ri->>T: POST /api/v1/rides {quote}
    T->>T: verify HMAC + rider + expiry locally (no call to pricing); trip stores rate card, cell, quote id (unique)
    T-)K: TripRequested {pickupCell} (outbox)
    loop every 15 s
        P->>X: count AVAILABLE drivers per cell (GEO index) → surge.supply.v1
    end
    K-)S: demand + supply, repartitioned by city
    S->>S: punctuate: 5-min demand / supply → clamp → EMA → spill to neighbours
    S-)K: surge.v1 {cell, multiplier} (each interval while surging; one 1.00 when it ends)
    K-)P: listener → SET surge:{city}:<cell> EX 180 (or DEL)
```

### Payments (Phase 6)

```mermaid
sequenceDiagram
    autonumber
    participant K as Kafka
    participant I as payment-service: intents
    participant DB as payments_db
    participant W as payment-service: worker
    participant PSP as payment provider
    participant T as trip-service
    K-)I: TripRequested / TripCompleted / TripCancelled (at least once)
    I->>DB: TX: inbox(event id) + intent (hold / capture / void), due now
    W->>DB: TX 1: claim due (SKIP LOCKED) + lease; mark operation IN FLIGHT
    W->>PSP: operation, Idempotency-Key trip:<id>:<op> (no TX open)
    alt answered
        W->>DB: TX 2: lease still mine? apply result + outbox event
    else timeout / crash
        Note over W,DB: still in flight → next round: GET /v1/operations/{key} (reconcile), never a blind retry
    end
    DB-)K: outbox → payment.events.v1 (PaymentAuthorized / Captured / Voided / Failed)
    K-)T: PaymentFailed(AUTHORIZE) → cancel trip (SYSTEM) → TripCancelled → dispatch releases the driver
```

## Cross-cutting conventions (already enforced)

- **Errors:** every servlet service returns `application/problem+json` with a stable `code`, the request
  `instance`, and `traceId` when tracing is active (`platform/common-web`).
- **Events:** every Kafka record carries the `EventEnvelope`; the record key is the aggregate id; trip events come
  from a transactional outbox (at-least-once, ordered per trip); consumers are idempotent; malformed events go to
  `<topic>.DLT`.
- **Service identity:** service-to-service calls carry OAuth2 client-credentials tokens with service roles.
- **Ids:** UUIDv7 (time-ordered) for primary keys and event ids.
- **Null-safety:** packages are `@NullMarked` (JSpecify); nullable values are explicitly `@Nullable`.
- **Infra drift:** test container images and Kafka topics are checked against Compose and the topic script in CI.
- **Bounded concurrency:** every servlet service sheds load above 256 in-flight requests (503 + Retry-After); the
  gateway caps connections per downstream service (ADR-0015).
