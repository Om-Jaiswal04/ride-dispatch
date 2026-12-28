package com.ridedispatch.driverstate;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of an on-shift driver.
 *
 * @param offerId pending/accepted offer while OFFERED
 * @param tripId  trip of the offer (OFFERED) or the assigned trip (ON_TRIP)
 * @param riderId the assigned trip's rider (ON_TRIP)
 */
public record DriverState(String cityId, UUID driverId, DriverStatus status, VehicleType vehicleType, GeoPoint position,
        Instant lastSeen, Instant since, @Nullable UUID offerId, @Nullable UUID tripId, @Nullable UUID riderId) {
}
