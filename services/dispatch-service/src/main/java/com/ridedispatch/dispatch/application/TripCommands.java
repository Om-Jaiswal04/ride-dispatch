package com.ridedispatch.dispatch.application;

import java.util.UUID;

/** Port: synchronous, idempotent commands to trip-service (the source of truth for trips). */
public interface TripCommands {

    enum Result {
        /** Done (or already done with the same arguments). */
        OK,
        /** The trip is no longer in a state that allows it (cancelled, already assigned to someone else, ...). */
        REJECTED,
        /** The driver is already on another active trip. */
        DRIVER_BUSY,
        /** No definitive answer (timeouts, trip-service down): the outcome is unknown — retry later. */
        UNAVAILABLE
    }

    Result assign(UUID tripId, UUID driverId);

    Result noDriverFound(UUID tripId);
}
