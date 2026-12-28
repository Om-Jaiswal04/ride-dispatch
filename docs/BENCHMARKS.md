# Benchmarks

Every number here was measured, with the setup needed to reproduce it. Failures are recorded too: they are where the
design improved.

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
