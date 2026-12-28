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

## Status

**Phase 0 — Foundations: complete.** Build system, shared platform libraries, local infrastructure and CI.
Next: Phase 1 (user-service, api-gateway, trip-service). See the [roadmap](docs/PLAN.md#16-phased-roadmap).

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

| Local endpoint | URL / address | Credentials |
|---|---|---|
| PostgreSQL | `localhost:5432` — `users_db`, `trips_db`, `payments_db` | one role per service, e.g. `trip_service` / `trip_service` |
| Redis | `localhost:6379` | — |
| Kafka | `localhost:9092` | — |
| Kafka UI | http://localhost:8085 | — |
| Prometheus | http://localhost:9090 (`obs` profile) | — |
| Grafana | http://localhost:3000 (`obs` profile) | anonymous |

All ports bind to `127.0.0.1` only. Credentials are for local development only.

## Repository layout

```
build-logic/            Gradle convention plugins (toolchain, strict compiler, tests, coverage)
gradle/libs.versions.toml   Version catalog — the single place versions are declared
platform/
  common-domain/        Framework-free value objects: GeoPoint (haversine), Money, UUIDv7 Ids, VehicleType
  common-events/        Kafka EventEnvelope, topic names, header names
  common-web/           RFC 9457 Problem Details error handling (auto-configured), ErrorCode contract
  common-test/          Testcontainers configs (Postgres, Redis, Kafka) with Spring Boot service connections
infra/
  docker-compose.yml    Local infrastructure
  postgres/init/        Database-per-service bootstrap (one role per service, cross-DB access revoked)
  kafka/                Explicit topic creation (partitions, retention, dead-letter topics)
  prometheus/, grafana/ Monitoring configuration
docs/                   Plan, architecture, ADRs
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
