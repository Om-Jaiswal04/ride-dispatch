# ADR-0009: Spring MVC on virtual threads for services; WebFlux only for connection-bound edge components

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 1

## Context
Services do blocking I/O (JDBC, Redis, HTTP). Reactive code avoids thread-per-request limits but costs readability,
debuggability and library compatibility (JDBC is blocking). Java 21+ virtual threads remove most of the scalability
reason to go reactive for request/response services.

## Decision
- user-service and trip-service (and future core services): **Spring MVC** with `spring.threads.virtual.enabled=true`.
  Straight-line blocking code, plain JDBC transactions, normal stack traces.
- api-gateway: **Spring Cloud Gateway on WebFlux/Netty** — it holds many concurrent proxied connections and does no
  blocking work. The realtime WebSocket gateway (Phase 2) follows the same reasoning.
- Shared libraries respect the split: `common-web`/`common-security` are servlet-only; `common-jwt` has no web-stack
  dependency so the reactive gateway can share validation rules (putting servlet jars on its classpath would make Spring
  Boot start it as a servlet app).

## Alternatives considered
| Option | Why not |
|---|---|
| Everything reactive (WebFlux + R2DBC) | Higher complexity everywhere for throughput we don't need at ~120 ride requests/s; R2DBC ecosystem is thinner |
| Everything MVC, incl. the gateway | Spring Cloud Gateway's MVC flavor exists, but a proxy with many slow downstream calls is the textbook case for non-blocking I/O |

## Consequences
- **Positive:** simple service code; reactive complexity confined to two small edge components.
- **Negative:** virtual threads pin on `synchronized` blocks in some libraries (largely fixed in JDK 24+ via JEP 491);
  watch for pinning in profiles (Phase 8).
- **Revisit when:** profiling shows thread-related bottlenecks in services.
