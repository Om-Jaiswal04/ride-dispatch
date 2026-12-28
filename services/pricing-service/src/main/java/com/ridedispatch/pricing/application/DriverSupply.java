package com.ridedispatch.pricing.application;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.time.Duration;
import java.util.List;
import java.util.OptionalDouble;

/** Read-only view of available drivers (the dispatch index in Redis). */
public interface DriverSupply {

    /** Straight-line distance to the nearest available driver of {@code type} within {@code radiusMeters}. */
    OptionalDouble nearestAvailableMeters(String cityId, VehicleType type, GeoPoint point, double radiusMeters);

    /** Positions of every available driver (all vehicle types) inside {@code bounds}. */
    List<GeoPoint> availablePositions(String cityId, BoundingBox bounds);

    /** Take or renew a lease so that a periodic job runs on one instance at a time. */
    boolean tryAcquireLease(String name, String owner, Duration ttl);
}
