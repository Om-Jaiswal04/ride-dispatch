package com.ridedispatch.loadtests;

import java.util.concurrent.ThreadLocalRandom;

/** Central Bengaluru, inside the blr service area of every service. */
final class Area {

    static final double MIN_LAT = 12.93;
    static final double MAX_LAT = 12.99;
    static final double MIN_LNG = 77.57;
    static final double MAX_LNG = 77.63;

    private Area() {
    }

    static double lat() {
        return ThreadLocalRandom.current().nextDouble(MIN_LAT, MAX_LAT);
    }

    static double lng() {
        return ThreadLocalRandom.current().nextDouble(MIN_LNG, MAX_LNG);
    }

    /** One step of a bounded random walk (~10-50 m). */
    static double step(double value, double min, double max) {
        double next = value + ThreadLocalRandom.current().nextDouble(-0.0004, 0.0004);
        return Math.min(max, Math.max(min, next));
    }
}
