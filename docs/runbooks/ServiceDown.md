# ServiceDown

**Meaning:** Prometheus has not been able to scrape a service for a minute.

**Impact:** depends on the service: api-gateway = full outage; trip-service = no new rides; dispatch-service =
no matching (sessions resume after restart); location-service = positions freeze; payment-service = holds and
captures queue up safely (intents are durable).

**Confirm:** `up{job="ride-dispatch-services"}`; the process or pod status; its last logs in Loki.

**Mitigate:** restart it. Every service is stateless or crash-safe (durable outbox, Redis sessions with leases,
durable payment intents). Then run the consistency checkers.
