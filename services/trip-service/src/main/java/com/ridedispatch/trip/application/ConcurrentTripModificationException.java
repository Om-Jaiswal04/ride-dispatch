package com.ridedispatch.trip.application;

import java.util.UUID;

/** Optimistic lock failure: someone else changed the trip after it was loaded. */
public class ConcurrentTripModificationException extends RuntimeException {

    public ConcurrentTripModificationException(UUID tripId, long expectedVersion) {
        super("trip " + tripId + " was modified concurrently (expected version " + expectedVersion + ")");
    }
}
