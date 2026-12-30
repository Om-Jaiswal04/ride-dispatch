# LocationIngestLagHigh

**Meaning:** the 99th percentile of ping-to-Redis lag is above 2 s for 5 minutes. Driver positions used for matching are
stale.

**Impact:** offers go to drivers who have moved on, so ETAs are wrong; stale drivers may be hidden late.

**Confirm:** *Location Pipeline* dashboard; `kafka_consumer_fetch_manager_records_lag_max{application="location-service"}`;
Redis latency.

**Likely causes:** location-service consumers behind (CPU, too few instances or partitions); Redis slow; a burst
of reconnecting drivers.

**Mitigate:** scale location-service (up to 24 instances, one per partition); pings older than 20 s are dropped by
design, so it catches up by skipping stale data.
