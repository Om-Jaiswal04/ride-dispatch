# PaymentsUnsettled

**Meaning:** payments whose next step (authorize, capture, void, reconcile) is more than 60 s overdue.

**Impact:** holds not placed (rides proceed; a failed hold would cancel them later), fares not captured yet, holds
not released. No money moves twice — the saga guarantees that — but it is late.

**Confirm:**
- `payments_unsettled`, `payment_psp_calls_seconds_count` by outcome.
- `SELECT trip_id, status, pending_op, outcome_unknown, attempts, next_attempt_at FROM payments
   WHERE next_attempt_at < now() - interval '60 seconds'`.
- The audit trail: `payment_attempts`.
- `scripts/check_payments.py`.

**Likely causes:** provider down (many `NOTEXECUTED`) or timing out (`UNKNOWN`, then `RECONCILE`); worker not running;
database slow.

**Mitigate:** restore the provider; the worker retries with backoff and reconciles unknown outcomes by key. Never
"retry by hand" outside the worker: it would bypass the idempotency and lease rules (ADR-0020).
