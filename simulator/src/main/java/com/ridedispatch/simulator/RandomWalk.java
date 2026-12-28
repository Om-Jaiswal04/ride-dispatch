package com.ridedispatch.simulator;

import com.ridedispatch.common.domain.GeoPoint;
import java.util.Random;
import org.jspecify.annotations.Nullable;

/**
 * Plausible driving: speed 4-14 m/s, heading drifts up to ±30° per step, bounces off the area's edges.
 * Deterministic for a given seed. While a target is set (driving to a pickup or a drop-off) it heads straight there
 * at the trip speed and stops exactly on it; a straight line between two points of the area stays inside it.
 *
 * <p>{@link #step} is called by one thread (the ping loop); position, target and heading may be read and the
 * target set from others.
 */
final class RandomWalk {

    private static final double METERS_PER_DEGREE_LAT = 111_320;

    private final Random random;
    private final SimulatorProperties.Area area;
    private volatile double lat;
    private volatile double lng;
    private volatile double headingDegrees;
    private volatile double speedMps;
    private volatile @Nullable GeoPoint target;
    private volatile double targetSpeedMps;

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

    /** Drive straight to {@code destination} at {@code speedMps}; {@code null} resumes wandering. */
    void steerTowards(@Nullable GeoPoint destination, double speedMps) {
        this.targetSpeedMps = speedMps;
        this.target = destination;
    }

    GeoPoint step(double seconds) {
        GeoPoint destination = target;
        if (destination != null) {
            return stepTowards(destination, seconds);
        }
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

    private GeoPoint stepTowards(GeoPoint destination, double seconds) {
        GeoPoint here = position();
        double distance = here.distanceMetersTo(destination);
        speedMps = targetSpeedMps;
        double meters = speedMps * seconds;
        if (meters >= distance) {
            lat = destination.lat();
            lng = destination.lng();
            return position();
        }
        double dNorth = (destination.lat() - here.lat()) * METERS_PER_DEGREE_LAT;
        double dEast = (destination.lng() - here.lng()) * METERS_PER_DEGREE_LAT * Math.cos(Math.toRadians(here.lat()));
        headingDegrees = normalize(Math.toDegrees(Math.atan2(dEast, dNorth)));
        double fraction = meters / Math.hypot(dNorth, dEast);
        lat = here.lat() + (destination.lat() - here.lat()) * fraction;
        lng = here.lng() + (destination.lng() - here.lng()) * fraction;
        return position();
    }

    private static double normalize(double degrees) {
        double d = degrees % 360;
        return d < 0 ? d + 360 : d;
    }
}
