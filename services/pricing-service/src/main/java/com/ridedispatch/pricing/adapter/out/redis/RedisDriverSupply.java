package com.ridedispatch.pricing.adapter.out.redis;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.pricing.application.DriverSupply;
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
}
