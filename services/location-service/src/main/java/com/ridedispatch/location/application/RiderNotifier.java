package com.ridedispatch.location.application;

import com.ridedispatch.common.domain.GeoPoint;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Pushes the assigned driver's live position to the rider waiting for, or riding in, the car. */
public interface RiderNotifier {

    /** Best effort and non-blocking: positions are superseded within seconds, so a lost one needs no retry. */
    void driverLocation(UUID riderId, UUID tripId, UUID driverId, GeoPoint position, @Nullable Double heading, Instant at);
}
