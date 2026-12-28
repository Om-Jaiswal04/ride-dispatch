package com.ridedispatch.simulator;

import com.ridedispatch.common.domain.GeoPoint;
import java.time.Duration;
import java.time.Instant;
import java.util.Random;

/** Concentrates part of the demand on one spot for a while (rd.simulator.rush-hour.*). Thread-safe. */
final class RushHour {

    private static final double METERS_PER_DEGREE = 111_320;

    private final SimulatorProperties.RushHour settings;
    private volatile Instant ridersStarted = Instant.MAX;

    RushHour(SimulatorProperties.RushHour settings) {
        this.settings = settings;
    }

    void ridersStarted(Instant at) {
        ridersStarted = at;
    }

    boolean active() {
        return settings.enabled() && activeAt(Duration.between(ridersStarted, Instant.now()));
    }

    boolean activeAt(Duration sinceRidersStarted) {
        return settings.enabled() && !sinceRidersStarted.isNegative()
                && sinceRidersStarted.compareTo(settings.from()) >= 0 && sinceRidersStarted.compareTo(settings.until()) < 0;
    }

    /** {@code null} unless this request should start at the hotspot. */
    GeoPoint pickupOrNull(Random random) {
        if (!active() || random.nextDouble() >= settings.share()) {
            return null;
        }
        return near(random);
    }

    /** A point uniformly distributed within the hotspot radius. */
    GeoPoint near(Random random) {
        double distance = settings.radiusMeters() * Math.sqrt(random.nextDouble());
        double bearing = random.nextDouble() * 2 * Math.PI;
        double dLat = distance * Math.cos(bearing) / METERS_PER_DEGREE;
        double dLng = distance * Math.sin(bearing) / (METERS_PER_DEGREE * Math.cos(Math.toRadians(settings.lat())));
        return GeoPoint.of(settings.lat() + dLat, settings.lng() + dLng);
    }

    GeoPoint hotspot() {
        return GeoPoint.of(settings.lat(), settings.lng());
    }

    Duration sinceRidersStarted() {
        return Duration.between(ridersStarted, Instant.now());
    }
}
