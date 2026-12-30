# DispatchFirstOfferSLOFastBurn / DispatchFirstOfferSLOSlowBurn

**Meaning:** more than 1% of trips waited longer than 2 s for their first offer (SLO: 99% within 2 s), at a rate that
would exhaust a 30-day error budget quickly. Fast burn (page): over 14.4× the sustainable rate for 1 h and 5 m.
Slow burn (ticket): over 6× for 6 h and 30 m.

**Impact:** riders stare at "finding a driver"; some give up.

**Confirm:**
- *Dispatch Overview* → time to first offer p50/p99, radius expansions, contention retries.
- `histogram_quantile(0.99, sum by (le) (rate(dispatch_time_to_first_offer_seconds_bucket[5m])))`
- Tempo: search `{name="dispatch step"}` sorted by duration; a slow trace shows where the time went (Redis, search
  rings, trip-service).

**Likely causes:**
1. **Supply, not speed:** few available drivers (`location_drivers_available`) or a hotspot; offers wait for
   declines and expiries. That is a product signal, not an outage (see BENCHMARKS Phase 3).
2. Dispatch pollers behind: CPU-starved instance, or Redis latency (the Redis spans inside `dispatch step` traces show it).
3. trip-service slow or failing, so confirmations retry (check `TripServiceCircuitOpen`).

**Mitigate:** scale dispatch-service (pollers drain due queues; sessions are crash-safe); fix Redis latency; for a
supply shortage, surge already raises prices — consider widening the search radii (`rd.dispatch.search-radii-meters`).
