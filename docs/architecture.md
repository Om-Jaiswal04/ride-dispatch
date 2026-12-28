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
    ops -- "metrics, traces, logs" --> rd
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
| `common-domain` (GeoPoint, Money, UUIDv7, VehicleType) | 0 | ✅ Done |
| `common-events` (envelope, topics, headers) | 0 | ✅ Done |
| `common-web` (RFC 9457 Problem Details, error codes) | 0 | ✅ Done |
| `common-test` (Testcontainers + service connections) | 0 | ✅ Done |
| Local infra (Postgres, Redis, Kafka, Kafka UI, Prometheus, Grafana) | 0 | ✅ Done |
| user-service, api-gateway, trip-service | 1 | ⏳ Next |
| realtime-gateway, location-service, simulator | 2 | — |
| dispatch-service | 3 | — |
| pricing-service | 5 | — |
| payment-service | 6 | — |

## Cross-cutting conventions (already enforced)

- **Errors:** every servlet service returns `application/problem+json` with a stable `code`, the request
  `instance`, and `traceId` when tracing is active (`platform/common-web`).
- **Events:** every Kafka record carries the `EventEnvelope`; the record key is the aggregate id; `traceparent`
  travels in headers (`platform/common-events`).
- **Ids:** UUIDv7 (time-ordered) for primary keys and event ids.
- **Null-safety:** packages are `@NullMarked` (JSpecify); nullable values are explicitly `@Nullable`.
- **Infra drift:** test container images and Kafka topics are checked against Compose and the topic script in CI.
