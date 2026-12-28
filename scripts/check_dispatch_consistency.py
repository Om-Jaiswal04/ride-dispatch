#!/usr/bin/env python3
"""Cross-checks the source of truth (trips_db) against live driver state (Redis) after a dispatch run.

Uses the local Compose containers. Exit code 0 = consistent. Checks:
  1. no driver has more than one active (driver-occupying) trip                      [SQL]
  2. every active trip's driver is ON_TRIP in Redis for exactly that trip            [SQL -> Redis]
  3. every ON_TRIP driver in Redis has that active trip in trips_db                  [Redis -> SQL]
  4. no OFFERED driver and no pending offer older than its deadline (+grace)         [Redis]
  5. no trip SEARCHING longer than the dispatch deadline (+grace)                    [SQL]
"""
import subprocess, sys, time

CITY = "blr"
GRACE_MS = 10_000
SEARCH_LIMIT_S = 150

def sql(query):
    out = subprocess.run(["docker", "exec", "ride-dispatch-postgres-1", "psql", "-U", "trip_service", "-d", "trips_db",
                          "-tAF", "|", "-c", query], capture_output=True, text=True, check=True).stdout
    return [line.split("|") for line in out.strip().splitlines() if line]

def redis(*args):
    return subprocess.run(["docker", "exec", "ride-dispatch-redis-1", "redis-cli", *args],
                          capture_output=True, text=True, check=True).stdout.strip()

failures = []
def check(ok, message):
    print(("  ok   " if ok else "  FAIL ") + message)
    if not ok:
        failures.append(message)

print("Dispatch consistency check")
active = sql("SELECT id, driver_id FROM trips WHERE status IN ('DRIVER_ASSIGNED','DRIVER_ARRIVED','IN_PROGRESS')")
doubles = sql("SELECT driver_id, count(*) FROM trips WHERE status IN ('DRIVER_ASSIGNED','DRIVER_ARRIVED','IN_PROGRESS') "
              "GROUP BY driver_id HAVING count(*) > 1")
check(not doubles, f"no driver on two active trips ({len(active)} active trips)")

mismatched = []
for trip_id, driver_id in active:
    status, trip = (redis("HMGET", f"drv:{{{CITY}}}:{driver_id}", "status", "tripId").splitlines() + ["", ""])[:2]
    if status != "ON_TRIP" or trip != trip_id:
        mismatched.append((trip_id, driver_id, status, trip))
check(not mismatched, f"every active trip's driver is ON_TRIP for it in Redis (mismatches: {mismatched[:3]})")

active_by_driver = {d: t for t, d in active}
on_trip_orphans, offered_overdue = [], []
cursor = "0"
now_ms = int(time.time() * 1000)
while True:
    reply = redis("SCAN", cursor, "MATCH", f"drv:{{{CITY}}}:*", "COUNT", "1000").splitlines()
    cursor, keys = reply[0], reply[1:]
    for key in keys:
        status, trip, offer_id = (redis("HMGET", key, "status", "tripId", "offerId").splitlines() + ["", "", ""])[:3]
        driver = key.split(":", 2)[2]
        if status == "ON_TRIP" and active_by_driver.get(driver) != trip:
            on_trip_orphans.append((driver, trip))
        if status == "OFFERED":
            expires = redis("HGET", f"offer:{{{CITY}}}:{offer_id}", "expiresAt")
            if not expires or int(expires) + GRACE_MS < now_ms:
                offered_overdue.append((driver, offer_id))
    if cursor == "0":
        break
check(not on_trip_orphans, f"every ON_TRIP driver has that active trip in trips_db (orphans: {on_trip_orphans[:3]})")
check(not offered_overdue, f"no driver stuck OFFERED past the offer deadline (stuck: {offered_overdue[:3]})")
overdue_offers = int(redis("ZCOUNT", f"offers:expiry:{{{CITY}}}", "-inf", str(now_ms - GRACE_MS)))
check(overdue_offers == 0, f"no pending offer past its deadline ({overdue_offers})")

stuck = sql(f"SELECT count(*) FROM trips WHERE status = 'SEARCHING' AND requested_at < now() - interval '{SEARCH_LIMIT_S} seconds'")
check(stuck[0][0] == "0", f"no trip SEARCHING longer than {SEARCH_LIMIT_S}s ({stuck[0][0]})")

summary = sql("SELECT status, count(*) FROM trips GROUP BY status ORDER BY status")
print("  trips by status: " + ", ".join(f"{s}={c}" for s, c in summary))
print("CONSISTENT" if not failures else f"INCONSISTENT: {len(failures)} check(s) failed")
sys.exit(1 if failures else 0)
