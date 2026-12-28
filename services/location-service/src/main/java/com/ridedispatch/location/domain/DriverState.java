package com.ridedispatch.location.domain;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.time.Instant;

/** Snapshot of an on-shift driver's live state. */
public record DriverState(String cityId, DriverStatus status, VehicleType vehicleType, GeoPoint position,
        Instant lastSeen, Instant since) {
}
