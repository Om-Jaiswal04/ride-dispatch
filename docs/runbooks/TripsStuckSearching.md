# TripsStuckSearching

**Meaning:** trips still SEARCHING 150 s after the request. Dispatch gives up at 120 s, so these trips are not being
worked on. The trip-service reconciler closes them as NO_DRIVER_FOUND at 3 minutes; the alert fires first.

**Impact:** riders wait for nothing, then get "no driver found".

**Confirm:**
- `trips_searching_stuck` (refreshed every 15 s).
- `scripts/check_dispatch_consistency.py` (check 5 lists them).
- Did dispatch receive the events? Check `kafka_consumer_fetch_manager_records_lag_max{application="dispatch-service"}`
  and trip-service's `rd_outbox_lag_seconds`. Take a stuck trip's trace id from its outbox row
  (`SELECT traceparent FROM outbox WHERE aggregate_id = '<trip>'` — the second dash-separated field), open it in
  Tempo, and see where it stops.

**Likely causes:** dispatch-service down or not consuming; outbox relay stuck (`OutboxLagging`); Redis unavailable
(sessions live there); a poison event blocking a partition (`DeadLettersPublished` — it should be dead-lettered, not
blocking).

**Mitigate:** restart or scale dispatch-service (sessions resume from Redis; a missing session is recreated on
redelivery). If Redis lost the sessions, the reconciler still closes the trips; riders can request again.
