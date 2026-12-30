package com.ridedispatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.DriverLocationPing;
import com.ridedispatch.common.test.MutableClock;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.driverstate.DriverState;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.driverstate.DriverStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Ingest and shift rules, with an in-memory store recording what reaches Redis. */
class LocationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private static final GeoPoint MG_ROAD = GeoPoint.of(12.9756, 77.6066);

    private final RecordingStore store = new RecordingStore();
    private final MutableClock clock = new MutableClock(NOW);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final List<String> forwardedToRiders = new ArrayList<>();
    private final RiderNotifier riders = (rider, trip, driver, position, heading, at) ->
            forwardedToRiders.add(rider + "|" + trip + "|" + driver + "|" + position.lat() + "|" + heading + "|" + at);
    private final LocationService service = new LocationService(store, riders, new LocationProperties(
            Duration.ofSeconds(20), Duration.ofSeconds(5), Duration.ofSeconds(20), Duration.ofHours(12),
            List.of(new LocationProperties.CityProperties("blr", 12.80, 77.40, 13.20, 77.85))), clock, meters);

    @Test
    void appliesOnlyEachDriversNewestPingAndDropsAgedOnes() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        store.shifts.put(a, "blr");
        store.shifts.put(b, "blr");

        LocationService.BatchResult result = service.applyPings(List.of(
                ping(a, 12.970, NOW.minusSeconds(3)),
                ping(a, 12.971, NOW.minusSeconds(1)),     // newest for a
                ping(a, 12.972, NOW.minusSeconds(2)),
                ping(b, 13.500, NOW.minusSeconds(1)),     // outside the area
                ping(b, 12.980, NOW.minusSeconds(30)),    // too old
                ping(offline, 12.97, NOW.minusSeconds(1))));

        assertThat(result).isEqualTo(new LocationService.BatchResult(6, 2, 1, 0, 1, 2));
        assertThat(store.updates).hasSize(2);
        assertThat(store.updates.get(a).position().lat()).isEqualTo(12.971);
        assertThat(store.updates.get(b).inArea()).isFalse();
        assertThat(store.shiftLookups).as("one batched lookup").isEqualTo(1);
        assertThat(meters.get("location.pings").tag("outcome", "applied").counter().count()).isEqualTo(2);
        assertThat(meters.get("location.ingest.lag").timer().count()).isEqualTo(2);
    }

    @Test
    void onTripDriversPingsAreForwardedToTheirRider() {
        UUID onTrip = UUID.randomUUID();
        UUID available = UUID.randomUUID();
        UUID rider = UUID.randomUUID();
        UUID trip = UUID.randomUUID();
        store.shifts.put(onTrip, "blr");
        store.shifts.put(available, "blr");
        store.riders.put(onTrip, new UUID[] {trip, rider});

        service.applyPings(List.of(
                new DriverLocationPing(1, onTrip, 12.971, 77.60, 90.0, 8.0, null, NOW.minusSeconds(1)),
                ping(available, 12.972, NOW.minusSeconds(1))));

        assertThat(forwardedToRiders).containsExactly(rider + "|" + trip + "|" + onTrip + "|12.971|90.0|" + NOW.minusSeconds(1));
        assertThat(meters.get("location.pings.forwarded").counter().count()).isEqualTo(1);
    }

    @Test
    void opsSnapshotsCountDriversByStatusAndAreSharedForASecond() {
        store.cityDrivers = List.of(
                driverState(DriverStatus.AVAILABLE), driverState(DriverStatus.AVAILABLE), driverState(DriverStatus.ON_TRIP));

        LocationService.OpsSnapshot first = service.opsSnapshot("blr");
        assertThat(first.drivers()).hasSize(3);
        assertThat(first.counts()).containsEntry(DriverStatus.AVAILABLE, 2L).containsEntry(DriverStatus.ON_TRIP, 1L)
                .containsEntry(DriverStatus.OFFERED, 0L).containsEntry(DriverStatus.STALE, 0L);
        assertThat(first.truncated()).isFalse();

        clock.advance(Duration.ofMillis(900));
        assertThat(service.opsSnapshot("blr")).as("cached").isSameAs(first);
        assertThat(store.cityScans).isEqualTo(1);
        clock.advance(Duration.ofMillis(100));
        assertThat(service.opsSnapshot("blr")).isNotSameAs(first);
        assertThat(store.cityScans).isEqualTo(2);

        assertThatThrownBy(() -> service.opsSnapshot("pune")).extracting(e -> ((ApiException) e).errorCode())
                .isEqualTo(LocationErrorCode.UNKNOWN_CITY);
    }

    private static DriverState driverState(DriverStatus status) {
        return new DriverState("blr", UUID.randomUUID(), status, VehicleType.ECONOMY, MG_ROAD, NOW, NOW, null, null, null);
    }

    @Test
    void goingOnlineRequiresVehicleLocationAndServiceArea() {
        UUID driver = UUID.randomUUID();
        assertThatThrownBy(() -> service.goOnline(driver, null, MG_ROAD)).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(LocationErrorCode.VEHICLE_NOT_REGISTERED);
        assertThatThrownBy(() -> service.goOnline(driver, VehicleType.ECONOMY, null))
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(LocationErrorCode.LOCATION_REQUIRED);
        assertThatThrownBy(() -> service.goOnline(driver, VehicleType.ECONOMY, GeoPoint.of(28.61, 77.21)))
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(LocationErrorCode.OUTSIDE_SERVICE_AREA);
        assertThat(store.shifts).isEmpty();
    }

    @Test
    void nearbyOutsideAnyServiceAreaIsEmpty() {
        assertThat(service.nearby(GeoPoint.of(28.61, 77.21), VehicleType.ECONOMY, 2000, 20).cityId()).isNull();
    }

    @Test
    void nearbyRoundsPositionsForPrivacy() {
        store.nearbyResult = List.of(GeoPoint.of(12.975649, 77.606651));
        assertThat(service.nearby(MG_ROAD, VehicleType.ECONOMY, 2000, 20).cars()).containsExactly(GeoPoint.of(12.9756, 77.6067));
    }

    private static DriverLocationPing ping(UUID driver, double lat, Instant receivedAt) {
        return new DriverLocationPing(1, driver, lat, 77.60, null, null, null, receivedAt);
    }

    record Update(GeoPoint position, boolean inArea) {
    }

    static final class RecordingStore implements DriverStateStore {
        final Map<UUID, String> shifts = new HashMap<>();
        final Map<UUID, Update> updates = new HashMap<>();
        final Map<UUID, UUID[]> riders = new HashMap<>();   // driver -> {trip, rider} while on a trip
        List<GeoPoint> nearbyResult = List.of();
        List<DriverState> cityDrivers = List.of();
        int cityScans;
        int shiftLookups;

        @Override public void goOnline(String c, UUID d, VehicleType t, GeoPoint p, Instant at, Duration s) { shifts.put(d, c); }
        @Override public DriverStateRedis.GoOfflineResult goOffline(String c, UUID d) {
            return shifts.remove(d) != null ? DriverStateRedis.GoOfflineResult.ENDED : DriverStateRedis.GoOfflineResult.WAS_NOT_ONLINE;
        }
        @Override public Optional<String> shiftCity(UUID d) { return Optional.ofNullable(shifts.get(d)); }
        @Override public Map<UUID, String> shiftCities(Collection<UUID> ids) {
            shiftLookups++;
            Map<UUID, String> r = new HashMap<>();
            ids.forEach(id -> { if (shifts.containsKey(id)) r.put(id, shifts.get(id)); });
            return r;
        }
        @Override public Optional<DriverState> state(String c, UUID d) {
            return Optional.of(new DriverState(c, d, DriverStatus.AVAILABLE, VehicleType.ECONOMY, MG_ROAD, NOW, NOW, null, null, null));
        }
        @Override public List<DriverState> cityDrivers(String c, int limit) {
            cityScans++;
            return cityDrivers.stream().limit(limit).toList();
        }
        @Override public List<LocationUpdate> updateLocations(List<DriverStateRedis.LocationCommand> pings) {
            List<LocationUpdate> results = new ArrayList<>();
            for (DriverStateRedis.LocationCommand ping : pings) {
                updates.put(ping.driverId(), new Update(ping.position(), ping.inServiceArea()));
                UUID[] trip = riders.get(ping.driverId());
                results.add(trip == null ? LocationUpdate.APPLIED : new LocationUpdate(UpdateResult.APPLIED, trip[0], trip[1]));
            }
            return results;
        }
        @Override public List<UUID> staleCandidates(String c, Instant cutoff, int limit) { return new ArrayList<>(); }
        @Override public boolean markStale(String c, UUID d, Instant cutoff, Instant now) { return false; }
        @Override public List<GeoPoint> nearby(String c, VehicleType t, GeoPoint center, double r, int limit) { return nearbyResult; }
        @Override public long availableCount(String c, VehicleType t) { return 0; }
        @Override public boolean tryAcquireLease(String n, String o, Duration ttl) { return true; }
    }
}
