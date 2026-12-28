package com.ridedispatch.pricing.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;

/**
 * Applies published multipliers to the store quotes read. A value older than the TTL is ignored (e.g. a replay of the
 * compacted topic after downtime must not resurrect yesterday's surge); 1.00 clears the cell.
 */
@Service
public class SurgeBoard {

    private final SurgeStore store;
    private final SurgeSettings settings;
    private final Clock clock;
    private final Counter applied;
    private final Counter cleared;
    private final Counter stale;

    public SurgeBoard(SurgeStore store, SurgeSettings settings, Clock clock, MeterRegistry meters) {
        this.store = store;
        this.settings = settings;
        this.clock = clock;
        this.applied = Counter.builder("pricing.surge.updates").tag("outcome", "applied").register(meters);
        this.cleared = Counter.builder("pricing.surge.updates").tag("outcome", "cleared").register(meters);
        this.stale = Counter.builder("pricing.surge.updates").tag("outcome", "stale").register(meters);
    }

    public void apply(String cityId, String cell, BigDecimal multiplier, Instant at) {
        Duration age = Duration.between(at, clock.instant());
        if (age.compareTo(settings.publishTtl()) >= 0) {
            stale.increment();
            return;
        }
        if (multiplier.compareTo(BigDecimal.ONE) <= 0) {
            store.clear(cityId, cell);
            cleared.increment();
        } else {
            store.put(cityId, cell, multiplier, settings.publishTtl().minus(age.isNegative() ? Duration.ZERO : age));
            applied.increment();
        }
    }
}
