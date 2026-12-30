# Ride Dispatch Platform

A real-time ride-matching backend (think: the dispatch core of a ride-hailing app), built to explore
distributed-systems problems in depth: geo-indexing under high write load, race-free driver reservation,
transactional outbox and idempotent consumers, stream-processed surge pricing, and sagas.

**Stack:** Java 25 · Spring Boot 4.2 · Spring Cloud 2026.0 · PostgreSQL 17 · Redis 8 · Kafka 4.4 (KRaft) ·
Gradle 9.9 · Testcontainers 2 · Docker Compose → Kubernetes

| Document | What's in it |
|---|---|
| [docs/PLAN.md](docs/PLAN.md) | Full architecture & build plan: requirements, estimates, data model, algorithms, roadmap |
| [docs/architecture.md](docs/architecture.md) | C4 diagrams and implementation status |
| [docs/adr/](docs/adr/) | Architecture Decision Records |
| [docs/BENCHMARKS.md](docs/BENCHMARKS.md) | Measured results, including the runs that failed and why |

## Status

| Phase | Scope | Status |
|---|---|---|
| 0 — Foundations | Build system, platform libraries, local infra, CI | ✅ Complete |
| 1 — Walking skeleton | user-service, trip-service, api-gateway | ✅ Complete — verified end to end through the gateway |
| 2 — Location pipeline | realtime-gateway, location-service, simulator, Grafana dashboard | ✅ Complete — 5,000 drivers, ingest p99 9.5 ms ([benchmarks](docs/BENCHMARKS.md)) |
| 3 — Dispatch core | dispatch-service, transactional outbox, atomic driver reservation, offers, service identity | ✅ Complete — 1,000 riders × 300 drivers, 0 double assignments ([benchmarks](docs/BENCHMARKS.md)) |
| 4 — Trip lifecycle | arrive / start code / complete, fees, re-dispatch, rider push, live ops map | ✅ Complete — 300 full trips, driver position to rider in 13 ms p50 ([benchmarks](docs/BENCHMARKS.md)) |
| 5 — Pricing & surge | pricing-service, HMAC-signed quotes, Kafka Streams surge over H3 cells | ✅ Complete — rush-hour surge rises and decays; tampered quotes rejected ([benchmarks](docs/BENCHMARKS.md)) |
| 6 — Payments saga | payment-service, mock provider with fault injection, reconciliation, failed hold cancels the trip | ✅ Complete — no double charge, proven by property test and a faulty-provider run ([benchmarks](docs/BENCHMARKS.md)) |
| 7 — Observability & resilience | Traces and logs across all services (Tempo, Loki), SLO alerts with tests and runbooks, circuit breaker, gateway rate limits, chaos suite | ✅ Complete — one ride = one trace across 5 services; Redis latency, dispatch kill, Kafka outage and Postgres restart under load with 0 invariant violations ([benchmarks](docs/BENCHMARKS.md)) |

See the [roadmap](docs/PLAN.md#16-phased-roadmap) and [implementation notes](docs/PLAN.md#162-implementation-log).

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| JDK | 25 recommended (17+ required to launch Gradle) | The build compiles with a Java 25 toolchain; if only an older JDK is installed, Gradle downloads JDK 25 automatically (Foojay resolver). |
| Docker | Engine 24+ with Compose v2 | Needed for local infra and for Testcontainers-based tests. Without Docker, those tests are **skipped**, not failed. |

On **WSL2**, give the VM enough memory for Kafka + Postgres + several JVMs — in `%UserProfile%\.wslconfig`:
```ini
[wsl2]
memory=12GB
```

## Quick start

```bash
# Build everything and run all tests
./gradlew build

# Start local infrastructure (Postgres, Redis, Kafka + topics, Kafka UI)
docker compose -f infra/docker-compose.yml up -d

# ...plus Prometheus and Grafana
docker compose -f infra/docker-compose.yml --profile obs up -d

# Stop (add -v to also delete the Postgres volume)
docker compose -f infra/docker-compose.yml down
```

### Run the services

Each in its own terminal (`bootRun` uses the `local` profile: ephemeral signing key, localhost infrastructure):

```bash
./gradlew :services:user-service:bootRun    # :8081
./gradlew :services:trip-service:bootRun    # :8082
./gradlew :services:pricing-service:bootRun # :8087  (quotes + surge; rides are requested with a quote)
./gradlew :services:mock-psp:run            # :8088  mock payment provider (faults: PUT /admin/faults)
./gradlew :services:payment-service:bootRun # :8089  payment saga: hold at request, capture/void at the end
./gradlew :services:api-gateway:bootRun     # :8080  <- clients talk to this one

./gradlew :services:location-service:bootRun   # :8084
./gradlew :services:realtime-gateway:bootRun   # :8083  <- driver WebSockets connect here
./gradlew :services:dispatch-service:bootRun   # :8086  (matching; uses the local dispatch-service client secret)

scripts/smoke-phase1.sh                     # end-to-end check through the gateway (17 checks)
```

### Simulate drivers

```bash
docker compose -f infra/docker-compose.yml --profile obs up -d       # + Prometheus/Grafana
./gradlew :simulator:bootRun --args='--rd.simulator.drivers=500 --rd.simulator.duration=5m'
# Grafana → "Ride Dispatch / Location Pipeline": http://localhost:3000/d/location-pipeline
```

Simulated drivers sign up (accounts are reused across runs), log in, go online over REST, stream a ping every 4 s
over the WebSocket and answer pushed offers (accept with probability `accept-probability`, else decline). An accepted
ride is driven end to end: to the pickup, `arrived`, `start` with the code the simulated rider shares in-process,
to the drop-off, `complete`. A few drivers hand rides back, type a wrong code first or (when no code comes) cancel as
a no-show; a few riders cancel. Add riders with `--rd.simulator.riders=1000 --rd.simulator.rider-mode=BURST` (all at
once) or `STEADY` (repeat with random gaps). `--rd.simulator.rush-hour.share=0.5 --rd.simulator.rush-hour.from=2m
--rd.simulator.rush-hour.until=6m` concentrates half the demand on one spot for a while; a probe quotes there every
15 s and logs the surge multiplier. At the end, riders stop requesting and in-flight rides get
`drain-timeout` (3 min) to finish.
After a run, `scripts/check_dispatch_consistency.py` cross-checks trips_db against Redis. `--rd.simulator.ramp-up=0s` starts them all at once (reconnect-storm test);
`--rd.simulator.go-offline-on-exit=false` makes them vanish abruptly (stale-detection test).

### Traces, logs, dashboards and alerts

```bash
docker compose -f infra/docker-compose.yml --profile obs up -d   # + Prometheus, Grafana, Tempo, Loki
export RD_OTLP_TRACES_ENDPOINT=http://localhost:4318/v1/traces   # set before starting the services;
export RD_OTLP_LOGS_ENDPOINT=http://localhost:3100/otlp/v1/logs  # unset = no export (tests, plain bootRun)
```

- **Traces:** Grafana → Explore → Tempo. A ride request is one trace from the gateway through trip-service, the
  outbox relay, dispatch, realtime-gateway and payment-service
  ([ADR-0021](docs/adr/0021-tracing-across-persisted-work.md)). Each span links to its logs, and Loki's
  `trace_id` field links back to the trace.
- **Dashboards:** `Dispatch Overview` (first-offer SLO, stuck searches, outbox lag, circuit breaker, dead letters),
  `Payments` (provider calls, latency and unknown outcomes, unsettled payments, outbox lag) and `Location Pipeline`.
- **Alerts:** `infra/prometheus/rules/ride-dispatch.yml`. These are multi-window burn-rate alerts on the
  first-offer SLO plus symptom alerts. Each one has a [runbook](docs/runbooks/) and promtool unit tests
  (`scripts/check-alert-rules.sh`, also run in CI).

### Chaos suite

```bash
docker compose -f infra/docker-compose.yml --profile chaos up -d   # + Toxiproxy in front of Redis
./gradlew bootJar :services:mock-psp:installDist
scripts/chaos_suite.py   # ~20 min: resets local data, starts every service, simulates load, injects faults
```

The suite injects Redis latency (Toxiproxy), kills dispatch-service with `kill -9`, pauses the Kafka broker and
restarts PostgreSQL. Then it requires both consistency checkers to pass: no driver on two trips, no stuck trip, and
money equal across trips, payments and the provider's ledger. It stops only the processes it started.

### Try it

```bash
GW=http://localhost:8080
curl -s -X POST $GW/api/v1/auth/signup -H 'Content-Type: application/json' \
  -d '{"role":"RIDER","name":"Asha","email":"asha@example.com","phone":"+919812345678","password":"correct-horse-battery"}'
TOKEN=$(curl -s -X POST $GW/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"asha@example.com","password":"correct-horse-battery"}' | python3 -c 'import sys,json;print(json.load(sys.stdin)["access_token"])')
QUOTE=$(curl -s -X POST $GW/api/v1/quotes -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"pickup":{"lat":12.9756,"lng":77.6066},"dropoff":{"lat":12.9352,"lng":77.6245},"vehicleType":"ECONOMY"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["quote"])')
curl -s -X POST $GW/api/v1/rides -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: my-first-ride-001' \
  -H 'Content-Type: application/json' -d "{\"quote\":\"$QUOTE\"}"
```

| API | Endpoints |
|---|---|
| Auth (public) | `POST /api/v1/auth/signup`, `/login`, `/refresh`, `/logout`; `GET /.well-known/jwks.json` |
| Account | `GET /api/v1/users/me` |
| Quotes (rider) | `POST /api/v1/quotes` `{pickup, dropoff, vehicleType}` → `{quoteId, quote, fare, surgeMultiplier, distanceMeters, etaToPickupSeconds, expiresAt}`; `quote` is a signed token, valid 2 minutes |
| Rides (rider) | `POST /api/v1/rides` `{"quote": "<token>"}` (requires `Idempotency-Key`; 422 `INVALID_QUOTE` / `QUOTE_EXPIRED`, 409 `QUOTE_ALREADY_USED`), `GET /api/v1/rides/{id}` (includes the 4-digit `startCode` while a driver is on the way — shown to the rider only), `POST /api/v1/rides/{id}/cancel` (fee after the 2-minute free window), `GET /api/v1/riders/me/rides?limit=&cursor=` |
| Rides (driver) | `GET /api/v1/rides/{id}`, `POST /api/v1/rides/{id}/arrived`, `/start` `{"code":"1234"}` (422 `INVALID_START_CODE` with `remainingAttempts`; 409 `START_CODE_LOCKED` after 5), `/complete` `{"end":{lat,lng}}` (final fare from the actual end point), `/cancel` (before arrival: the ride is re-dispatched) |
| Drivers | `PUT/GET /api/v1/drivers/me/availability` (driver), `GET /api/v1/drivers/nearby?lat=&lng=&vehicleType=` (rider map) |
| Driver WebSocket | `ws://localhost:8083/ws/driver` with `Authorization: Bearer …` (or `?access_token=`); send `{"type":"LOC","lat":..,"lng":..,"heading":..,"speed":..,"ts":..}` every ~4 s; receive `OFFER`, `OFFER_CLOSED`, `TRIP_UPDATE` |
| Rider WebSocket | `ws://localhost:8083/ws/rider` (rider JWT); receive-only: `TRIP_UPDATE` `{tripId, event, status, at, ...}` on every status change and `DRIVER_LOCATION` `{tripId, driverId, lat, lng, heading, at}` while a driver is assigned; send `{"type":"PING"}` (→ `PONG`) at least every 60 s |
| Payments | `GET /api/v1/payments/{tripId}` (the trip's rider, or OPERATOR) → `{status, authorized, captured, shortfall, failureReason, settling}`; rides also show `paymentStatus` |
| Operations | `GET /api/v1/ops/drivers?city=blr` (OPERATOR): every on-shift driver with exact position, status and trip; live map at http://localhost:8080/ops/map.html |
| Offers (driver) | `POST /api/v1/offers/{id}/accept` (200 ASSIGNED / 202 CONFIRMING / 409), `POST /api/v1/offers/{id}/decline`, `GET /api/v1/offers/current` |
| Service tokens | `POST /api/v1/auth/token` (OAuth2 client credentials, form-encoded) — for services only |

Errors are always `application/problem+json` with a stable `code` (e.g. `RIDE_ALREADY_ACTIVE`, `INVALID_CREDENTIALS`).

| Local endpoint | URL / address | Credentials |
|---|---|---|
| **API gateway** | http://localhost:8080 | JWT from `/api/v1/auth/login` |
| user-service / trip-service / location-service / dispatch-service / pricing-service / payment-service | http://localhost:8081 / :8082 / :8084 / :8086 / :8087 / :8089 (direct; prefer the gateway) | JWT |
| Mock payment provider | http://localhost:8088 (`/v1/**` needs `Bearer sk_local_mock`; `/admin/faults`, `/admin/ledger`) | local only |
| realtime-gateway (WebSocket) | ws://localhost:8083/ws/driver, ws://localhost:8083/ws/rider | driver / rider JWT |
| **Operations map** | http://localhost:8080/ops/map.html | `ops@ride-dispatch.local` / `ops-local-password` (local profile only) |
| PostgreSQL | `localhost:5432` — `users_db`, `trips_db`, `payments_db` | one role per service, e.g. `trip_service` / `trip_service` |
| Redis | `localhost:6379` | — |
| Kafka | `localhost:9092` | — |
| Kafka UI | http://localhost:8085 | — |
| Prometheus | http://localhost:9090 (`obs` profile) | — |
| Grafana | http://localhost:3000 (`obs` profile) | anonymous |
| Tempo / Loki | http://localhost:3200 / http://localhost:3100 (`obs` profile; OTLP in on :4318 / `:3100/otlp`) | — |
| Toxiproxy | API http://localhost:8474, Redis proxy `localhost:26379` (`chaos` profile) | — |

All ports bind to `127.0.0.1` only. Credentials are for local development only.

## Repository layout

```
build-logic/            Gradle convention plugins (toolchain, strict compiler, tests, coverage)
gradle/libs.versions.toml   Version catalog — the single place versions are declared
platform/
  common-domain/        Framework-free value objects: GeoPoint (haversine), Money, UUIDv7 Ids, Role, Clocks
  common-events/        Kafka EventEnvelope, topic names, header names
  common-web/           RFC 9457 Problem Details error handling (auto-configured), ErrorCode contract
  common-jwt/           JWT claim names + validation rules (web-stack independent); test token issuer + JWKS server
  common-security/      Servlet JWT resource server (auto-configured): 401/403 Problem Details, AuthenticatedUser
  common-test/          Testcontainers configs, MutableClock, HttpTestClient
  common-observability/ Tracing/log-export defaults, trace context across persisted work, Kafka dead letters
  driver-state/         Live driver state in Redis: key schema + the Lua scripts that are the only way to change it
  quote/                Signed fare quotes (HMAC token format, key rotation) shared by pricing and trip services
  outbox/               Transactional outbox writer + ordered relay, shared by trip and payment services
services/
  api-gateway/          Spring Cloud Gateway (WebFlux): routing, edge JWT check, edge Problem Details
  user-service/         Accounts, bcrypt, RS256 access tokens, rotating refresh tokens, JWKS
  trip-service/         Trip state machine, idempotent ride requests, history (keyset pagination)
  location-service/     Driver shifts, Kafka ping ingest → Redis GEO via Lua, stale sweeper, rider map
  realtime-gateway/     Driver WebSocket edge (WebFlux): auth, validation, throttling → Kafka; pushes offers
  dispatch-service/     Matching: sessions, rings, atomic reservation, offers, assignment via trip-service
  pricing-service/      Quotes (H3 cell, rate card, surge, ETA), supply sampling, Kafka Streams surge topology
  payment-service/      Payment saga: intents from trip events, leasing worker, reconciliation, outbox
  mock-psp/             Mock card provider (JDK HTTP server): idempotent ledger, lookups, fault injection
simulator/              Thousands of simulated drivers through the public APIs (virtual threads)
scripts/                Smoke test, consistency checkers, chaos suite, alert-rule and ignored-sources guards
infra/
  docker-compose.yml    Local infrastructure
  postgres/init/        Database-per-service bootstrap (one role per service, cross-DB access revoked)
  kafka/                Explicit topic creation (partitions, retention, dead-letter topics)
  prometheus/, grafana/ Metrics, alert rules (+ promtool tests), dashboards
  tempo/                Trace storage configuration
docs/                   Plan, architecture, ADRs, runbooks
```

## Engineering conventions

- **Strict compilation:** `-Xlint:all -Werror` — warnings fail the build.
- **Null-safety:** every package is `@NullMarked` ([JSpecify](https://jspecify.dev)).
- **Error contract:** servlet services return `application/problem+json` with a stable machine-readable `code`;
  internal exception messages are never leaked to clients.
- **Tests:** JUnit 6 + AssertJ; property-based tests with jqwik; ArchUnit for dependency rules; Testcontainers
  for anything touching real infrastructure (never mocks of Postgres/Redis/Kafka).
- **Drift guards:** a unit test fails if test container images differ from `docker-compose.yml`, or if the Kafka
  topic script differs from `Topics.java` (including dead-letter partition counts).
- **Decisions are written down:** anything hard to reverse gets an ADR.
