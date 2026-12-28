# ADR-0001: Build as independently deployable services in a single Gradle monorepo, introduced incrementally

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 0 — Foundations

## Context
The platform has workloads with very different profiles (PLAN.md §3–4):

| Workload | Profile | Consistency need |
|---|---|---|
| Location ingest | ~12.5k writes/s, ephemeral, bursty | Eventual; last-write-wins |
| Dispatch/matching | CPU-bound, latency-sensitive | Atomic reservations (Redis) |
| Trips | ~120 writes/s peak, durable | Strong (ACID), source of truth |
| Payments | Low volume, financial | Strong + idempotent + auditable |
| WebSocket gateway | Connection-bound (tens of thousands of sockets) | None (stateless relay) |

A single deployable would force them to scale together (e.g. adding pods for socket capacity also multiplies
DB connection pools), share one failure domain, and share one runtime model (blocking vs. reactive).

At the same time this is built by one engineer: per-service repositories, duplicated build logic and
cross-repo version bumps would cost far more than they return.

## Decision
- Each workload above becomes its **own Spring Boot service** (own process, own datastore where it has one,
  own scaling policy), communicating via Kafka events for facts and synchronous REST only for commands that need
  an immediate authoritative answer (ADR-007).
- All services live in **one Gradle multi-module repository**, sharing:
  - convention plugins in `build-logic/` (toolchain, compiler strictness, test setup),
  - one version catalog (`gradle/libs.versions.toml`) and the Spring Boot BOM as a Gradle platform,
  - small, stable `platform/` libraries (value objects, event envelope, error contract, test containers).
- Services are **introduced only when a roadmap phase needs them** (Phase 1 starts with three), not scaffolded
  up front.
- `platform/` libraries must stay thin: no business logic, no shared persistence models. Sharing a domain
  model across services would recreate a distributed monolith.

## Alternatives considered
| Option | Pros | Cons | Why not |
|---|---|---|---|
| Modular monolith (one deployable, enforced module boundaries) | Simplest ops, in-process calls, one DB transaction | One scaling unit, one failure domain, one runtime model | A strong choice for most products; rejected here because independent scaling of ingest/dispatch/sockets is the core learning goal and is visible in the requirements |
| Polyrepo (one repo per service) | Hard isolation, independent CI | Duplicated build logic, cross-repo changes for shared contracts, version skew | Overhead not justified for one team |
| All services scaffolded on day one | "Complete" structure early | Empty services rot, premature boundaries | Boundaries should be drawn when the behavior exists |

## Consequences
- **Positive:** independent scaling and failure isolation; one `./gradlew build` verifies all contracts together;
  atomic commits across a producer and its consumers.
- **Negative:** distributed-systems costs are real — network failures, eventual consistency, distributed tracing,
  more moving parts locally (mitigated by Compose profiles and small heaps).
- **Negative:** a monorepo makes it *easy* to couple services through shared code; guarded by keeping
  `platform/` thin and by ArchUnit rules.
- **Revisit when:** multiple teams own different services (consider polyrepo or stricter module ownership), or if
  operational overhead outweighs the scaling benefit (consider collapsing low-traffic services into one deployable).
