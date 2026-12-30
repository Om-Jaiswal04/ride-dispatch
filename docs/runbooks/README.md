# Runbooks

One per alert in `infra/prometheus/rules/ride-dispatch.yml` (CI checks that each exists). Every runbook answers:
what it means, who is affected, how to confirm, what to do.

Common tools:
- **Grafana:** http://localhost:3000 — dashboards *Dispatch Overview*, *Payments*, *Location Pipeline*; Explore →
  Tempo (traces) and Loki (logs). Every log line carries `trace_id`, and every span links to its logs.
- **Prometheus:** http://localhost:9090 (alerts at `/alerts`).
- **Consistency checkers:** `scripts/check_dispatch_consistency.py` and `scripts/check_payments.py` compare the
  sources of truth with live state.

| Alert | Severity | Runbook |
|---|---|---|
| DispatchFirstOfferSLOFastBurn / SlowBurn | page / ticket | [DispatchFirstOfferSLOBurn](DispatchFirstOfferSLOBurn.md) |
| TripsStuckSearching | page | [TripsStuckSearching](TripsStuckSearching.md) |
| OutboxLagging | page | [OutboxLagging](OutboxLagging.md) |
| TripServiceCircuitOpen | page | [TripServiceCircuitOpen](TripServiceCircuitOpen.md) |
| LocationIngestLagHigh | page | [LocationIngestLagHigh](LocationIngestLagHigh.md) |
| ServiceDown | page | [ServiceDown](ServiceDown.md) |
| DeadLettersPublished | ticket | [DeadLettersPublished](DeadLettersPublished.md) |
| PaymentsUnsettled | ticket | [PaymentsUnsettled](PaymentsUnsettled.md) |
| KafkaConsumerLagHigh | ticket | [KafkaConsumerLagHigh](KafkaConsumerLagHigh.md) |
