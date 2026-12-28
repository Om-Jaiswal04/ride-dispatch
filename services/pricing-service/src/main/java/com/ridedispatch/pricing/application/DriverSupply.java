package com.ridedispatch.pricing.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.util.OptionalDouble;

/** Read-only view of available drivers (the dispatch index in Redis). */
public interface DriverSupply {

    /** Straight-line distance to the nearest available driver of {@code type} within {@code radiusMeters}. */
    OptionalDouble nearestAvailableMeters(String cityId, VehicleType type, GeoPoint point, double radiusMeters);
}
