# To do — Phases 8 and 9

## Phase 8 (scale and performance)
- [ ] Run `scripts/perf_run.py rides --riders 1200 --sim-drivers 2000` (120 rides/s). Record request latency,
      time to first offer, outbox lag and Hikari pending/acquire time. Tune the Hikari pool only if the data shows
      waiting.
- [ ] Re-run `scripts/chaos_suite.py` with all Phase 8 changes (batched ingest under Redis latency, Kafka pause,
      Postgres restart).
- [ ] Quick end-to-end check in the second city: run the simulator with a Mumbai area, then a quote and a ride.
- [ ] BENCHMARKS: add the rides results; add the matching study and the city-sharding/cluster notes.
- [ ] PLAN §16.2: Phase 8 log entries (Gatling as a library, 1.05 s pings, batching, script source, untraced pings,
      linger, Lettuce observations, `bom`) and gotchas:
  - Lettuce `awaitAll` throws on the first failure;
  - `RedisScript.of(Resource)` cost;
  - signup hashes before its duplicate check;
  - Spring `executePipelined` needs a dedicated connection and fails on a cluster.
- [ ] PLAN §16.1 Phase 8 row with the exact test count; README and architecture status rows.

## Phase 9 (deploy and polish)
- [ ] `scripts/k8s-up.sh` on a fresh k3d cluster: images build and import, KEDA installs, every pod becomes ready,
      and the ingress answers on :8080 (smoke test: signup, quote, ride).
- [ ] KEDA demo: under load, dispatch scales 1 → 4 and its consumer lag drains. Record a timeline of replicas vs lag
      and render it as an SVG chart for the README.
- [ ] Rolling deploy check: `helm upgrade` with zero failed requests during the rollout.
- [ ] README polish: problem statement, architecture diagram, design decisions (ADR table), how to run (Compose and
      k8s), benchmark highlights.
- [ ] ADR for the deployment shape (chart layout, secrets created outside the chart, KEDA on lag).

## Wrap-up
- [ ] Full build, `check-ignored-sources.sh`, `check-alert-rules.sh`, `check-city-config.py`, `check-helm.sh`.
- [ ] Commit; verify a fresh clone with `--no-build-cache --no-configuration-cache`; update memory.
- [ ] Remove `context.md` and `todo.md` once Phases 8/9 are finished (or fold them into the docs).
