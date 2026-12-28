package com.ridedispatch.location.application;

import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.location.domain.CityArea;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Hides drivers whose heartbeats stopped (app killed, phone offline, tunnel). One instance per city does the work at
 * a time (Redis lease); the marking itself is idempotent and race-safe, so a lease overlap during failover only costs
 * duplicate work, never correctness. Also refreshes the available-drivers gauges.
 */
@Service
public class StaleDriverSweeper {

    private static final Logger log = LoggerFactory.getLogger(StaleDriverSweeper.class);
    private static final int BATCH = 1_000;

    private final DriverStateStore store;
    private final LocationProperties properties;
    private final List<CityArea> cities;
    private final Clock clock;
    private final String instanceId = UUID.randomUUID().toString();
    private final Counter swept;
    private final Map<String, AtomicLong> available = new ConcurrentHashMap<>();

    public StaleDriverSweeper(DriverStateStore store, LocationProperties properties, Clock clock, MeterRegistry meters) {
        this.store = store;
        this.properties = properties;
        this.cities = properties.cityAreas();
        this.clock = clock;
        this.swept = Counter.builder("location.drivers.swept")
                .description("Drivers hidden because their heartbeats stopped").register(meters);
        for (CityArea city : cities) {
            for (VehicleType type : VehicleType.values()) {
                AtomicLong value = new AtomicLong();
                available.put(city.id() + ":" + type, value);
                Gauge.builder("location.drivers.available", value, AtomicLong::get)
                        .tag("city", city.id()).tag("vehicle_type", type.name())
                        .description("Drivers currently visible to matching").register(meters);
            }
        }
    }

    /** @return number of drivers marked stale across all cities this run (by this instance) */
    public int sweep() {
        int total = 0;
        Instant now = clock.instant();
        Instant cutoff = now.minus(properties.staleAfter());
        // Lease outlives one interval comfortably, but expires fast enough for another instance to take over.
        Duration leaseTtl = properties.sweepInterval().multipliedBy(3);
        for (CityArea city : cities) {
            if (!store.tryAcquireLease("sweeper:{" + city.id() + "}", instanceId, leaseTtl)) {
                continue;
            }
            int marked = 0;
            List<UUID> candidates;
            do {
                candidates = store.staleCandidates(city.id(), cutoff, BATCH);
                for (UUID driverId : candidates) {
                    if (store.markStale(city.id(), driverId, cutoff, now)) {
                        marked++;
                    }
                }
            } while (candidates.size() == BATCH);
            if (marked > 0) {
                log.info("Marked {} driver(s) stale in {}", marked, city.id());
            }
            swept.increment(marked);
            total += marked;
            for (VehicleType type : VehicleType.values()) {
                available.get(city.id() + ":" + type).set(store.availableCount(city.id(), type));
            }
        }
        return total;
    }
}
