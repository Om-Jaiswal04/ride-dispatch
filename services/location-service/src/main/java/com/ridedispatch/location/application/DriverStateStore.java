package com.ridedispatch.location.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.driverstate.DriverState;
import com.ridedispatch.driverstate.DriverStateRedis;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Port to the live driver state (Redis). Every mutating operation is atomic per driver. */
public interface DriverStateStore {

    enum UpdateResult { APPLIED, NOT_ONLINE, OUT_OF_ORDER }

    /** @param riderId set when the ping was applied to a driver on a trip: the rider to forward the position to */
    record LocationUpdate(UpdateResult result, @Nullable UUID tripId, @Nullable UUID riderId) {

        public static final LocationUpdate APPLIED = new LocationUpdate(UpdateResult.APPLIED, null, null);
        public static final LocationUpdate NOT_ONLINE = new LocationUpdate(UpdateResult.NOT_ONLINE, null, null);
        public static final LocationUpdate OUT_OF_ORDER = new LocationUpdate(UpdateResult.OUT_OF_ORDER, null, null);
    }

    void goOnline(String cityId, UUID driverId, VehicleType vehicleType, GeoPoint position, Instant at, Duration maxShift);

    DriverStateRedis.GoOfflineResult goOffline(String cityId, UUID driverId);

    /** City of the driver's current shift, if on shift. */
    Optional<String> shiftCity(UUID driverId);

    /** Batched {@link #shiftCity} — one round trip for many drivers. Drivers not on shift are absent. */
    Map<UUID, String> shiftCities(Collection<UUID> driverIds);

    Optional<DriverState> state(String cityId, UUID driverId);

    /** Every on-shift driver of a city, any status, up to {@code limit} (operations views only). */
    List<DriverState> cityDrivers(String cityId, int limit);

    /**
     * Applies one ping per driver (at most one per driver per call), each atomically, sharing the round trips.
     * Results are in input order.
     */
    List<LocationUpdate> updateLocations(List<DriverStateRedis.LocationCommand> pings);

    /** Drivers whose last ping is at or before {@code cutoff}, oldest first. */
    List<UUID> staleCandidates(String cityId, Instant cutoff, int limit);

    /** @return whether the driver was marked stale (false if a fresh ping arrived meanwhile, or not AVAILABLE) */
    boolean markStale(String cityId, UUID driverId, Instant cutoff, Instant now);

    /** AVAILABLE drivers of a type within {@code radiusMeters}, nearest first. */
    List<GeoPoint> nearby(String cityId, VehicleType vehicleType, GeoPoint center, double radiusMeters, int limit);

    long availableCount(String cityId, VehicleType vehicleType);

    /** Take or renew a lease named {@code name} for {@code owner}; true if {@code owner} holds it afterwards. */
    boolean tryAcquireLease(String name, String owner, Duration ttl);
}
