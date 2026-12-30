# Context — where the project stands (2026-12-30)

Ride Dispatch: an Uber-style dispatch backend in Java 25 / Spring Boot 4.2. The full plan is in `docs/PLAN.md`
(phases 0–9, §16). Phases 0–7 are complete and committed. **Phases 8 and 9 are in progress**; this commit is a WIP
snapshot of them.

## Toolchain (this machine)
- JDK 25 at `~/.local/share/jdks/current`: `export JAVA_HOME=~/.local/share/jdks/current PATH=$JAVA_HOME/bin:$PATH`
  before `./gradlew`.
- Docker 29 (Compose profiles: core, `obs`, `chaos`). `kubectl` 1.38, `helm` 4.3.3 and `k3d` 5.9.0 are in
  `~/.local/bin`, each verified against its published SHA-256.
- The k3d kubeconfig goes to `~/.config/ride-dispatch/kubeconfig`, never `~/.kube/config`.

## Phase 8 (scale and performance): done so far
- **`load-tests/`**: Gatling 3.17 as a plain library, run through the `gatlingRun` JavaExec task. The official
  Gradle plugin is untested on Gradle 9.
  - Simulations: `AccountsSimulation` (creates the load accounts once), `DriverPingSimulation`,
    `RideRequestSimulation`.
  - Rider phones use +9191…, because +919000000001 belongs to the local operator account.
- **`scripts/perf_run.py`** runs `provision`, `ingest` and `rides`. It reports a steady-state window from Prometheus,
  Redis commandstats and Gatling's HTML statistics, with optional JFR and Toxiproxy latency.
  `scripts/rdlocal.py` holds the helpers shared with `chaos_suite.py`.
- **Optimizations, measured at 12,500 pings/s** (table in `docs/BENCHMARKS.md`, Phase 8):
  1. `DriverStateRedis.updateLocations` batches round trips: async EVALSHA on Lettuce's shared connection, with an
     EVAL retry on NOSCRIPT. Applied pings went from 4.1k/s (17 s lag) to 12.5k/s (49 ms p99); with Redis at +1 ms,
     from 1.4k/s to 12.5k/s.
  2. Lua scripts are read once into strings. `RedisScript.of(Resource)` re-checks jar URLs on every call, which cost
     10–16% of location-service's CPU.
  3. Telemetry pings are untraced (`PingPublisher.untraced`). Tracing had cost 23% of realtime-gateway's CPU.
  4. realtime-gateway `linger.ms` 5 → 25, and Lettuce observations off in location-service. Together these took the
     two services from 4.6 to 1.9 cores.
- **City sharding:**
  - Mumbai (`bom`) is added to every city config.
  - `scripts/check-city-config.py` checks they agree (in CI).
  - `DriverStateClusterTest` runs every driver-state script on a real 3-node Redis Cluster, with each city on a
    different node.
  - `cityDrivers` is cluster-safe: it scans the node that owns the slot, and reads asynchronously.
- **Matching study:** `dispatch.domain.matching.Matching` implements greedy and Hungarian assignment, proven by a
  jqwik brute-force property test. The study is `BatchedMatchingStudyTest`; the decision is ADR-0022.
- `cityDrivers` and other changes are covered by tests: driver-state 33, location 19, dispatch 29, realtime 25,
  pricing 20, trip 82 (all green at the time of this commit).

## Phase 9 (deploy and polish): written, not yet run against a cluster
- `infra/docker/Dockerfile.service` (layered boot jar, non-root) and `Dockerfile.mock-psp`. mock-psp now has
  `MOCK_PSP_BIND`.
- Helm chart `deploy/helm/ride-dispatch`:
  - dev-grade infrastructure: Postgres and Kafka StatefulSets, Redis, and a topics Job;
  - the 8 services, from one template;
  - PDBs, KEDA ScaledObjects (dispatch 1–4 and location 1–8, on Kafka lag), a Traefik ingress, and a NetworkPolicy
    for mock-psp;
  - secrets come from the `rd-secrets` Secret, created by the script.
- `scripts/k8s-up.sh` builds, creates the k3d cluster, imports images, installs KEDA and the chart.
  `scripts/k8s-down.sh` deletes the cluster. `scripts/check-helm.sh` runs lint, render and the embedded-file check
  (in CI).

## Interrupted
- The ride-throughput run (`perf_run.py rides`, 120 rides/s) was stopped before its window, so there are no results
  yet. Its services were shut down cleanly.
- `docs/PLAN.md` has no Phase 8/9 log entries yet. README, architecture and PLAN §16.1 are not updated for Phases 8/9.

## Raw results
Perf results live in `/tmp/rd-perf-<label>.*/result.json` (not in the repo); `docs/BENCHMARKS.md` has the summary.
