# ADR-0021: One trace per ride, carried across persisted work; OTLP export only when configured

- **Status:** Accepted
- **Date:** 2026-12-30
- **Phase:** 7

## Context
Phase 7's definition of done asks for one trace that follows a ride from the rider's request to assignment across at
least four services. Automatic instrumentation (Micrometer Tracing over OpenTelemetry, W3C `traceparent` over HTTP
and Kafka) covers synchronous hops. It cannot see the three places where this design deliberately **defers work
through storage**:
- the transactional outbox, where events are published later by a relay thread;
- dispatch sessions, where a scheduled poller sends offers;
- the driver's accept, which is a different user's request about the same ride.

## Decision
- **`platform/common-observability`** on every service: Micrometer Tracing (OpenTelemetry bridge), W3C propagation,
  Kafka producer and listener observations on, sampling 1.0 (local scale), no OTLP *metrics* push (Prometheus
  scrapes). An `ObservationPredicate` drops per-scheduler-tick and per-security-filter spans, so traces stay
  readable: the outbox relay alone polls 10×/s.
- **Persisted trace context** (`StoredTraceContext`): the W3C `traceparent` of the current span is stored with the
  deferred work and continued when the work resumes:
  - the **outbox** stores it per row (`outbox.traceparent`), and the relay publishes each row in a child span. Kafka
    instrumentation then carries the trace to every consumer;
  - a **dispatch session** remembers it (a field in its Redis hash), and every poller step runs as its child: search,
    reservation, offer push;
  - the **accept** is the driver's own trace, with a span **link** to the ride's trace. A child span would misattribute
    a different user's request; a link keeps both navigable.
- **Export only when asked:** `RD_OTLP_TRACES_ENDPOINT` (Tempo) and `RD_OTLP_LOGS_ENDPOINT` (Loki, OTLP) enable export.
  Without them, spans and trace ids in logs still exist, but nothing reaches for a collector (tests, plain local
  runs). Logs go through the OpenTelemetry Logback bridge with `trace_id` and `span_id` attached, so Grafana jumps
  trace → logs → trace.
- **JDK `HttpClient` calls** (dispatch → trip-service, payment → provider) use Micrometer's `HttpClient`
  instrumentation, so they propagate context and produce client spans.

## Alternatives considered
| Option | Why not |
|---|---|
| OpenTelemetry Java agent | Zero code, but it still cannot connect persisted work (outbox, Redis sessions); explicit context storage is needed either way |
| Debezium/CDC for the outbox, propagating headers | A larger infrastructure change (Phase 8 option); the row column achieves the same for the trace |
| Make the accept a child span of the ride | Wrong causality: it is the driver's request, with its own latency and errors |
| Always-on export to a default endpoint | Every test and plain run would log export failures and waste resources |

## Consequences
- **Positive:** one trace shows the rider's request, the outbox hop, dispatch's steps, the Redis calls, the offer
  pushed by realtime-gateway, and the payment hold. Verified live: 5 services, 18 spans; the accept trace links back;
  Loki returns that trace's log lines. A mutation-checked test pins the outbox hop.
- **Negative:** traces of long searches have many step spans (one per poll round), which is useful but large. The
  stored context is extra data per outbox row and session.
