# Redis Lua scripts (location-service)

Every script receives the same KEYS layout, so all keys a script may touch are declared (required for Redis Cluster;
`{city}` hash tags keep one city's keys in one slot):

| KEYS | Key | Type |
|---|---|---|
| 1 | `drv:{city}:<driverId>` | HASH: status, vt, lat, lng, ts (epoch ms, gateway receive time), since |
| 2 | `seen:{city}` | ZSET: driverId → last ping ts (drives the stale sweeper) |
| 3 | `geo:{city}:ECONOMY` | GEO: AVAILABLE drivers only |
| 4 | `geo:{city}:PREMIUM` | GEO |
| 5 | `geo:{city}:XL` | GEO |

ARGV[1] is always the driver id. Scripts run atomically, so no ping, sweep or go-offline can interleave inside one.
