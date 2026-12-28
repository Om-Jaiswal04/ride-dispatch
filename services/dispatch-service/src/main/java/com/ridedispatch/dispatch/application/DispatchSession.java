package com.ridedispatch.dispatch.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The search for one trip's driver (ephemeral, in Redis).
 *
 * @param ring     index into the configured search radii
 * @param offerId  current offer while OFFERED
 * @param driverId offered driver (OFFERED) or the driver being confirmed (CONFIRMING) / assigned (DONE)
 */
public record DispatchSession(UUID tripId, String cityId, UUID riderId, VehicleType vehicleType, GeoPoint pickup,
        Instant requestedAt, Instant deadline, int ring, Status status, @Nullable UUID offerId, @Nullable UUID driverId,
        int offersMade) {

    public enum Status {
        /** Looking for a driver to reserve. */
        SEARCHING,
        /** One driver holds a pending offer. */
        OFFERED,
        /** A driver accepted; trip-service has not confirmed the assignment yet (it was unreachable). */
        CONFIRMING,
        /** Finished: assigned, cancelled or no driver found. */
        DONE
    }

    public DispatchSession with(Status newStatus, @Nullable UUID newOfferId, @Nullable UUID newDriverId) {
        return new DispatchSession(tripId, cityId, riderId, vehicleType, pickup, requestedAt, deadline, ring, newStatus,
                newOfferId, newDriverId, offersMade);
    }

    public DispatchSession withRing(int newRing) {
        return new DispatchSession(tripId, cityId, riderId, vehicleType, pickup, requestedAt, deadline, newRing, status,
                offerId, driverId, offersMade);
    }

    public DispatchSession offered(UUID newOfferId, UUID newDriverId) {
        return new DispatchSession(tripId, cityId, riderId, vehicleType, pickup, requestedAt, deadline, ring, Status.OFFERED,
                newOfferId, newDriverId, offersMade + 1);
    }
}
