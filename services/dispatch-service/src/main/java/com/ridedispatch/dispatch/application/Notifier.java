package com.ridedispatch.dispatch.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.time.Instant;
import java.util.UUID;

/** Port: real-time messages to drivers (delivered over their WebSocket by realtime-gateway). Best effort. */
public interface Notifier {

    void offer(UUID driverId, UUID offerId, UUID tripId, GeoPoint pickup, VehicleType vehicleType, double distanceMeters, Instant expiresAt);

    /** The offer is no longer acceptable (expired, trip cancelled). */
    void offerClosed(UUID driverId, UUID offerId, String reason);
}
