package com.ridedispatch.pricing.adapter.out.redis;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.pricing.application.DriverSupply;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import org.springframework.stereotype.Component;

/** Reads the dispatch GEO index (available, fresh, inside the area); never writes driver state. */
@Component
class RedisDriverSupply implements DriverSupply {

    private final DriverStateRedis drivers;

    RedisDriverSupply(DriverStateRedis drivers) {
        this.drivers = drivers;
    }

    @Override
    public OptionalDouble nearestAvailableMeters(String cityId, VehicleType type, GeoPoint point, double radiusMeters) {
        return drivers.nearby(cityId, type, point, radiusMeters, 1).stream().mapToDouble(DriverStateRedis.Nearby::distanceMeters)
                .findFirst();
    }

    @Override
    public List<GeoPoint> availablePositions(String cityId, BoundingBox bounds) {
        GeoPoint center = GeoPoint.of((bounds.minLat() + bounds.maxLat()) / 2, (bounds.minLng() + bounds.maxLng()) / 2);
        double radius = center.distanceMetersTo(GeoPoint.of(bounds.maxLat(), bounds.maxLng())) + 1_000;
        List<GeoPoint> positions = new ArrayList<>();
        for (VehicleType type : VehicleType.values()) {
            drivers.nearby(cityId, type, center, radius, MAX_SAMPLE).forEach(n -> positions.add(n.position()));
        }
        return positions;
    }

    @Override
    public boolean tryAcquireLease(String name, String owner, Duration ttl) {
        return drivers.tryAcquireLease(name, owner, ttl);
    }

    /** Far above a city's fleet; a cap so one sample can never be unbounded. */
    private static final int MAX_SAMPLE = 200_000;
}
