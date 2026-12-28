package com.ridedispatch.simulator;

import com.ridedispatch.common.domain.GeoPoint;
import java.util.Random;

/**
 * Plausible driving: speed 4-14 m/s, heading drifts up to ±30° per step, bounces off the area's edges.
 * Deterministic for a given seed.
 */
final class RandomWalk {

    private static final double METERS_PER_DEGREE_LAT = 111_320;

    private final Random random;
    private final SimulatorProperties.Area area;
    private double lat;
    private double lng;
    private double headingDegrees;
    private double speedMps;

    RandomWalk(long seed, SimulatorProperties.Area area) {
        this.random = new Random(seed);
        this.area = area;
        this.lat = area.minLat() + random.nextDouble() * (area.maxLat() - area.minLat());
        this.lng = area.minLng() + random.nextDouble() * (area.maxLng() - area.minLng());
        this.headingDegrees = random.nextDouble() * 360;
        this.speedMps = 4 + random.nextDouble() * 10;
    }

    GeoPoint position() {
        return GeoPoint.of(lat, lng);
    }

    double heading() {
        return headingDegrees;
    }

    /**
     * Heading rounded to one decimal for the wire, staying inside [0, 360): plain {@code %.1f} formatting turns
     * 359.97 into "360.0", which the realtime-gateway (correctly) rejects as out of range.
     */
    static double wireHeading(double degrees) {
        double rounded = Math.round(degrees * 10) / 10.0;
        return rounded >= 360 ? rounded - 360 : rounded;
    }

    double speed() {
        return speedMps;
    }

    GeoPoint step(double seconds) {
        headingDegrees = normalize(headingDegrees + (random.nextDouble() - 0.5) * 60);
        speedMps = Math.clamp(speedMps + (random.nextDouble() - 0.5) * 2, 4, 14);
        double meters = speedMps * seconds;
        double radians = Math.toRadians(headingDegrees);
        double nextLat = lat + Math.cos(radians) * meters / METERS_PER_DEGREE_LAT;
        double nextLng = lng + Math.sin(radians) * meters / (METERS_PER_DEGREE_LAT * Math.cos(Math.toRadians(lat)));
        if (nextLat < area.minLat() || nextLat > area.maxLat()) {
            headingDegrees = normalize(180 - headingDegrees);   // reflect north/south
            nextLat = Math.clamp(nextLat, area.minLat(), area.maxLat());
        }
        if (nextLng < area.minLng() || nextLng > area.maxLng()) {
            headingDegrees = normalize(360 - headingDegrees);   // reflect east/west
            nextLng = Math.clamp(nextLng, area.minLng(), area.maxLng());
        }
        lat = nextLat;
        lng = nextLng;
        return position();
    }

    private static double normalize(double degrees) {
        double d = degrees % 360;
        return d < 0 ? d + 360 : d;
    }
}
