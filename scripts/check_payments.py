#!/usr/bin/env python3
"""Cross-checks money after a run: trips_db (what happened), payments_db (what payment-service believes) and the mock
provider's own ledger (what was actually charged). Exit code 0 = consistent. Uses the local Compose containers and
the mock provider on localhost:8088.

Per trip:
  - exactly one payment; at most one hold at the provider; at most one capture per hold, never above the hold
  - COMPLETED            -> captured min(final fare, hold), at the provider too
  - CANCELLED with a fee -> captured the fee
  - other cancellations, NO_DRIVER_FOUND -> hold released (or never placed)
  - a declined hold      -> the trip was cancelled by the platform, nothing held
  - still active         -> hold in place
  - trips.payment_status mirrors the payment; nothing is left unsettled
"""
import json, subprocess, sys, urllib.request
from decimal import Decimal

def sql(db, user, query):
    out = subprocess.run(["docker", "exec", "ride-dispatch-postgres-1", "psql", "-U", user, "-d", db, "-tAF", "|", "-c", query],
                         capture_output=True, text=True, check=True).stdout
    return [line.split("|") for line in out.strip().splitlines() if line]

def d(value):
    return Decimal(value) if value not in ("", None) else None

trips = {r[0]: dict(status=r[1], cancelled_by=r[2], final=d(r[3]), fee=d(r[4]), payment_status=r[5] or None)
         for r in sql("trips_db", "trip_service",
                      "SELECT id, status, coalesce(cancelled_by,''), coalesce(final_fare::text,''), "
                      "coalesce(cancellation_fee::text,''), coalesce(payment_status,'') FROM trips")}
payments = {r[0]: dict(status=r[1], hold=d(r[2]), captured=d(r[3]), intent=r[4], due=r[5] == "t")
            for r in sql("payments_db", "payment_service",
                         "SELECT trip_id, status, auth_amount::text, coalesce(captured_amount::text,''), intent, "
                         "(next_attempt_at IS NOT NULL AND next_attempt_at < now() - interval '60 seconds') FROM payments")}
attempts = dict(sql("payments_db", "payment_service", "SELECT outcome, count(*) FROM payment_attempts GROUP BY 1"))
ledger = json.load(urllib.request.urlopen("http://localhost:8088/admin/ledger"))
holds = {}
for a in ledger["authorizations"]:
    holds.setdefault(a["reference"], []).append(a)

failures = []
def fail(trip, message):
    failures.append(f"{trip}: {message}")

counts = {}
for trip, t in trips.items():
    p = payments.get(trip)
    h = holds.get(trip, [])
    key = f"{t['status']}/{p['status'] if p else 'NO_PAYMENT'}"
    counts[key] = counts.get(key, 0) + 1
    if p is None:
        fail(trip, "no payment"); continue
    if len(h) > 1:
        fail(trip, f"{len(h)} holds at the provider")
    for a in h:
        if a["captureExecutions"] > 1:
            fail(trip, "captured more than once")
        if Decimal(a["captured"]) > Decimal(a["amount"]):
            fail(trip, "captured above the hold")
    hold = h[0] if h else None
    if p["due"]:
        fail(trip, "payment still unsettled after 60 s")
    if p["status"] in ("DECLINED", "AUTH_FAILED"):
        if hold is not None:
            fail(trip, "declined but something is held")
        if t["status"] in ("SEARCHING", "DRIVER_ASSIGNED", "DRIVER_ARRIVED", "IN_PROGRESS", "COMPLETED"):
            fail(trip, f"hold failed but the trip is {t['status']}")
        elif t["status"] == "CANCELLED" and t["cancelled_by"] != "SYSTEM" and p["status"] == "DECLINED":
            pass   # the rider/driver cancelled before the decline arrived: fine
        continue
    if t["status"] == "COMPLETED":
        expected = min(t["final"], p["hold"])
        if p["status"] != "CAPTURED" or p["captured"] != expected:
            fail(trip, f"completed: payment {p['status']} {p['captured']} != expected {expected}")
        elif hold is None or hold["status"] != "CAPTURED" or Decimal(hold["captured"]) != expected:
            fail(trip, f"completed: provider shows {hold and hold['status']} {hold and hold['captured']}")
    elif t["status"] == "CANCELLED" and t["fee"]:
        expected = min(t["fee"], p["hold"])
        if p["status"] != "CAPTURED" or p["captured"] != expected or hold is None or Decimal(hold["captured"]) != expected:
            fail(trip, f"fee {t['fee']}: payment {p['status']} {p['captured']}, provider {hold and hold['captured']}")
    elif t["status"] in ("CANCELLED", "NO_DRIVER_FOUND"):
        if p["status"] != "VOIDED" or (hold is not None and hold["status"] != "VOIDED"):
            fail(trip, f"{t['status']}: payment {p['status']}, provider {hold and hold['status']}")
    else:   # still active at the end of the run
        if p["status"] not in ("AUTHORIZED", "AUTH_PENDING"):
            fail(trip, f"active trip but payment {p['status']}")
    mirror = {"CAPTURED": "CAPTURED", "VOIDED": "VOIDED", "AUTHORIZED": "AUTHORIZED", "AUTH_PENDING": None}
    want = mirror.get(p["status"], "FAILED")
    if want and t["payment_status"] != want and not (p["status"] == "VOIDED" and t["payment_status"] is None):
        fail(trip, f"trip payment_status {t['payment_status']} != {want}")

orphans = [ref for ref in holds if ref not in trips]
for ref in orphans:
    fail(ref, "provider hold for an unknown trip")
captured_db = sum((p["captured"] or Decimal(0)) for p in payments.values())
captured_psp = sum(Decimal(a["captured"]) for a in ledger["authorizations"])
if captured_db != captured_psp:
    failures.append(f"total captured: payments_db {captured_db} != provider {captured_psp}")

print("Payment consistency check")
print(f"  trips {len(trips)}, payments {len(payments)}, provider holds {len(ledger['authorizations'])}, declines {ledger['declined']}")
print("  trip/payment outcomes: " + ", ".join(f"{k}={v}" for k, v in sorted(counts.items())))
print("  provider calls by outcome: " + ", ".join(f"{k}={v}" for k, v in sorted(attempts.items())))
print(f"  captured: payments_db {captured_db} = provider {captured_psp}")
for f in failures[:20]:
    print("  FAIL " + f)
print("CONSISTENT" if not failures else f"INCONSISTENT ({len(failures)} problems)")
sys.exit(1 if failures else 0)
