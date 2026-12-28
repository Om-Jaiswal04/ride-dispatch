package com.ridedispatch.location.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.location.domain.DriverState;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Port to the live driver state (Redis). Every mutating operation is atomic per driver. */
public interface DriverStateStore {

    enum UpdateResult { APPLIED, NOT_ONLINE, OUT_OF_ORDER }

    void goOnline(String cityId, UUID driverId, VehicleType vehicleType, GeoPoint position, Instant at, Duration maxShift);

    /** @return whether the driver was online */
    boolean goOffline(String cityId, UUID driverId);

    /** City of the driver's current shift, if on shift. */
    Optional<String> shiftCity(UUID driverId);

    /** Batched {@link #shiftCity} — one round trip for many drivers. Drivers not on shift are absent. */
    Map<UUID, String> shiftCities(Collection<UUID> driverIds);

    Optional<DriverState> state(String cityId, UUID driverId);

    UpdateResult updateLocation(String cityId, UUID driverId, GeoPoint position, Instant receivedAt, boolean inServiceArea);

    /** Drivers whose last ping is at or before {@code cutoff}, oldest first. */
    List<UUID> staleCandidates(String cityId, Instant cutoff, int limit);

    /** @return whether the driver was marked stale (false if a fresh ping arrived meanwhile) */
    boolean markStale(String cityId, UUID driverId, Instant cutoff);

    /** AVAILABLE drivers of a type within {@code radiusMeters}, nearest first. */
    List<GeoPoint> nearby(String cityId, VehicleType vehicleType, GeoPoint center, double radiusMeters, int limit);

    long availableCount(String cityId, VehicleType vehicleType);

    /** Take or renew a lease named {@code name} for {@code owner}; true if {@code owner} holds it afterwards. */
    boolean tryAcquireLease(String name, String owner, Duration ttl);
}
