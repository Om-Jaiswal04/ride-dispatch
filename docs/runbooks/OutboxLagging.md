# OutboxLagging

**Meaning:** a service (trip-service or payment-service) has outbox rows older than 30 s that were not published to
Kafka. Changes are committed, but the rest of the system has not heard about them.

**Impact:** trip-service: no dispatch for new rides, no payment holds, no rider pushes. payment-service: trips do not
learn about declines or captures.

**Confirm:** `rd_outbox_pending`, `rd_outbox_lag_seconds`; logs `Outbox relay failed` (Loki:
`{service_name="trip-service"} |= "Outbox relay"`).

**Likely causes:** Kafka unavailable or rejecting writes; the relay's database transaction failing; every instance
stopped. (Only one instance relays at a time — the advisory lock — so a stuck instance holding the lock is
possible: its transaction must be killed.)

**Mitigate:** restore Kafka; the relay resumes on its own, in order, at-least-once (consumers are idempotent). If a
session holds the lock: `SELECT pid FROM pg_locks WHERE locktype = 'advisory'` and terminate it.
