package com.ridedispatch.pricing.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.pricing.domain.PricingCity;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Counts available drivers per H3 cell and publishes one sample per city — the supply side of surge. Runs on one
 * instance at a time (a Redis lease); a duplicate sample from a lease hand-over is harmless (latest wins).
 */
@Service
public class SupplySampler {

    /** A city's available drivers per cell at {@code atMillis}; cells without drivers are absent. */
    public record Sample(String cityId, long atMillis, Map<String, Long> cells) {
    }

    /** Publishes samples to the surge topology. */
    public interface SamplePublisher {
        void publish(Sample sample);
    }

    private static final Logger log = LoggerFactory.getLogger(SupplySampler.class);
    private static final String LEASE = "pricing-supply-sampler";

    private final List<PricingCity> cities;
    private final DriverSupply supply;
    private final Cells cells;
    private final SamplePublisher publisher;
    private final SurgeSettings settings;
    private final Clock clock;
    private final String instanceId = UUID.randomUUID().toString();

    public SupplySampler(PricingProperties properties, DriverSupply supply, Cells cells, SamplePublisher publisher,
            SurgeSettings settings, Clock clock) {
        this.cities = properties.pricingCities();
        this.supply = supply;
        this.cells = cells;
        this.publisher = publisher;
        this.settings = settings;
        this.clock = clock;
    }

    public void sample() {
        if (!supply.tryAcquireLease(LEASE, instanceId, settings.sampleInterval().multipliedBy(3))) {
            return;
        }
        for (PricingCity city : cities) {
            try {
                Map<String, Long> perCell = new HashMap<>();
                for (GeoPoint driver : supply.availablePositions(city.id(), city.bounds())) {
                    perCell.merge(cells.cellOf(driver), 1L, Long::sum);
                }
                publisher.publish(new Sample(city.id(), clock.millis(), Map.copyOf(perCell)));
            } catch (RuntimeException e) {
                log.warn("Supply sample for {} failed: {}", city.id(), e.toString());
            }
        }
    }

    Duration interval() {
        return settings.sampleInterval();
    }
}
