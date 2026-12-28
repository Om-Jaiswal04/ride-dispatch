package com.ridedispatch.location.application;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.location.domain.CityArea;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.location.*}.
 *
 * @param staleAfter    no ping for this long → driver hidden from matching (5 missed 4-second pings)
 * @param sweepInterval pause between sweeper runs (fixed delay, so the period is this plus the sweep's own duration);
 *                      worst-case hide delay = staleAfter + sweepInterval + sweep duration (measured: 26 s for 5,000
 *                      drivers vanishing at once)
 * @param maxPingAge    pings older than this when processed are dropped (they would be stale anyway)
 * @param maxShift      live state expires after this even if never ended explicitly (driving-hours policy)
 * @param cities        service areas; must match trip-service's (Phase 8: shared configuration source)
 */
@ConfigurationProperties("rd.location")
public record LocationProperties(
        @DefaultValue("20s") Duration staleAfter,
        @DefaultValue("5s") Duration sweepInterval,
        @DefaultValue("20s") Duration maxPingAge,
        @DefaultValue("12h") Duration maxShift,
        List<CityProperties> cities) {

    public record CityProperties(String id, double minLat, double minLng, double maxLat, double maxLng) {
    }

    public List<CityArea> cityAreas() {
        if (cities == null || cities.isEmpty()) {
            throw new IllegalStateException("rd.location.cities must define at least one city");
        }
        return cities.stream()
                .map(c -> new CityArea(c.id(), new BoundingBox(c.minLat(), c.minLng(), c.maxLat(), c.maxLng())))
                .toList();
    }
}
