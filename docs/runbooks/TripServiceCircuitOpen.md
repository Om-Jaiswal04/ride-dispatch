# TripServiceCircuitOpen

**Meaning:** dispatch-service stopped calling trip-service because most recent calls failed (5xx, timeouts) or were
very slow. It retries with 3 trial calls every 10 s.

**Impact:** drivers who accept get "confirming"; assignments are confirmed once trip-service recovers (the accept
is kept and retried, or resolved by the TripDriverAssigned event). New searches continue.

**Confirm:** `dispatch_trip_breaker_state` (1 open, 2 half-open), `dispatch_trip_breaker_rejected_total`; trip-service
health and latency; dispatch logs `Circuit breaker to trip-service`.

**Likely causes:** trip-service down, overloaded (load shedding: 503), or its database slow.

**Mitigate:** fix trip-service (scale, database). The breaker closes on its own after successful trial calls. Do not
restart dispatch to "reset" it: that only removes the protection.
