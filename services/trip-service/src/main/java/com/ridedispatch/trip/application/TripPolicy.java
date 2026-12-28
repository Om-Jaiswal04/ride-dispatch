package com.ridedispatch.trip.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.trips.policy.*}: business tunables.
 *
 * @param minTripDistanceMeters straight-line minimum between pickup and dropoff
 * @param roadDistanceFactor    straight-line → road distance estimate (until OSRM, Phase 8)
 * @param idempotencyKeyTtl     how long a key is remembered; retries later than this create a new ride
 */
@ConfigurationProperties("rd.trips.policy")
public record TripPolicy(
        @DefaultValue("300") double minTripDistanceMeters,
        @DefaultValue("1.35") double roadDistanceFactor,
        @DefaultValue("24h") Duration idempotencyKeyTtl) {

    public TripPolicy {
        if (minTripDistanceMeters <= 0 || roadDistanceFactor < 1 || idempotencyKeyTtl.isNegative() || idempotencyKeyTtl.isZero()) {
            throw new IllegalArgumentException("invalid rd.trips.policy settings");
        }
    }
}
