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
 * @param freeCancellationWindow rider cancellations within this time after a driver was assigned are free
 * @param maxSearchTime         safety net: trips still SEARCHING after this are closed as NO_DRIVER_FOUND by the
 *                              reconciler (dispatch gives up earlier; this catches lost events or a dispatch outage)
 */
@ConfigurationProperties("rd.trips.policy")
public record TripPolicy(
        @DefaultValue("300") double minTripDistanceMeters,
        @DefaultValue("1.35") double roadDistanceFactor,
        @DefaultValue("24h") Duration idempotencyKeyTtl,
        @DefaultValue("3m") Duration maxSearchTime,
        @DefaultValue("2m") Duration freeCancellationWindow) {

    public TripPolicy {
        if (minTripDistanceMeters <= 0 || roadDistanceFactor < 1 || idempotencyKeyTtl.isNegative() || idempotencyKeyTtl.isZero()) {
            throw new IllegalArgumentException("invalid rd.trips.policy settings");
        }
    }
}
