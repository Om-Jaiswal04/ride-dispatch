package com.ridedispatch.location.adapter.out.redis;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.driverstate.DriverState;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.location.application.DriverStateStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

/** Adapter onto the shared driver-state scripts (platform/driver-state), which are tested there against real Redis. */
@Repository
class RedisDriverStateStore implements DriverStateStore {

    private final DriverStateRedis driverState;

    RedisDriverStateStore(StringRedisTemplate redis) {
        this.driverState = new DriverStateRedis(redis);
    }

    @Override
    public void goOnline(String cityId, UUID driverId, VehicleType vehicleType, GeoPoint position, Instant at, Duration maxShift) {
        driverState.goOnline(cityId, driverId, vehicleType, position, at, maxShift);
    }

    @Override
    public DriverStateRedis.GoOfflineResult goOffline(String cityId, UUID driverId) {
        return driverState.goOffline(cityId, driverId);
    }

    @Override
    public Optional<String> shiftCity(UUID driverId) {
        return driverState.shiftCity(driverId);
    }

    @Override
    public Map<UUID, String> shiftCities(Collection<UUID> driverIds) {
        return driverState.shiftCities(driverIds);
    }

    @Override
    public Optional<DriverState> state(String cityId, UUID driverId) {
        return driverState.state(cityId, driverId);
    }

    @Override
    public List<DriverState> cityDrivers(String cityId, int limit) {
        return driverState.cityDrivers(cityId, limit);
    }

    @Override
    public List<LocationUpdate> updateLocations(List<DriverStateRedis.LocationCommand> pings) {
        return driverState.updateLocations(pings).stream().map(RedisDriverStateStore::toUpdate).toList();
    }

    private static LocationUpdate toUpdate(DriverStateRedis.LocationUpdate update) {
        UpdateResult result = switch (update.result()) {
            case APPLIED -> UpdateResult.APPLIED;
            case NOT_ONLINE -> UpdateResult.NOT_ONLINE;
            case OUT_OF_ORDER -> UpdateResult.OUT_OF_ORDER;
        };
        return new LocationUpdate(result, update.tripId(), update.riderId());
    }

    @Override
    public List<UUID> staleCandidates(String cityId, Instant cutoff, int limit) {
        return driverState.staleCandidates(cityId, cutoff, limit);
    }

    @Override
    public boolean markStale(String cityId, UUID driverId, Instant cutoff, Instant now) {
        return driverState.markStale(cityId, driverId, cutoff, now);
    }

    @Override
    public List<GeoPoint> nearby(String cityId, VehicleType vehicleType, GeoPoint center, double radiusMeters, int limit) {
        return driverState.nearby(cityId, vehicleType, center, radiusMeters, limit).stream()
                .map(DriverStateRedis.Nearby::position).toList();
    }

    @Override
    public long availableCount(String cityId, VehicleType vehicleType) {
        return driverState.availableCount(cityId, vehicleType);
    }

    @Override
    public boolean tryAcquireLease(String name, String owner, Duration ttl) {
        return driverState.tryAcquireLease(name, owner, ttl);
    }
}
