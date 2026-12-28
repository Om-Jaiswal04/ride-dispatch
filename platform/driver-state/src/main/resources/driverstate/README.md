# Driver-state Lua scripts

The only way to change live driver state. Shared by location-service and dispatch-service.

KEYS layout (every key a script may touch is declared — required for Redis Cluster; `{city}` hash tags keep a city in
one slot):

| KEYS | Key | Type |
|---|---|---|
| 1 | `drv:{city}:<driverId>` | HASH: status, vt, lat, lng, ts (last ping, epoch ms), since, area ('1' inside the service area), offerId, tripId, riderId (ON_TRIP only) |
| 2 | `seen:{city}` | ZSET driverId → when to check staleness next (last ping ts) |
| 3–5 | `geo:{city}:ECONOMY` / `PREMIUM` / `XL` | GEO: AVAILABLE drivers inside the service area only |
| 6 | `offer:{city}:<offerId>` | HASH: tripId, driverId, state (PENDING / ACCEPTED / DECLINED / EXPIRED), expiresAt, createdAt (offer scripts) |
| 7 | `offers:expiry:{city}` | ZSET "<offerId>\|<driverId>" → expiresAt (offer scripts) |

ARGV[1] is always the driver id.

Invariants:
- A driver is in a GEO set iff status = AVAILABLE and area = '1'.
- A driver holds at most one offer; `drv.offerId` is set iff status = OFFERED.
- `drv.riderId` is set only while ON_TRIP (written at assignment, removed on release); pings are forwarded to that rider.
- Accept, decline and expire each require the offer to be PENDING, so exactly one of them can win.
- A released driver re-enters the index only if its last ping is fresh; otherwise it becomes STALE.
