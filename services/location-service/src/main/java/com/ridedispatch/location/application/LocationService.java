package com.ridedispatch.location.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.DriverLocationPing;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.location.domain.CityArea;
import com.ridedispatch.driverstate.DriverState;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.driverstate.DriverStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** Driver shifts, location ingest and nearby search. */
@Service
public class LocationService {

    /** Outcome counts of a processed batch (for logging and tests). */
    public record BatchResult(int received, int applied, int notOnline, int outOfOrder, int tooOld, int superseded) {
    }

    public static final int MAX_NEARBY = 50;
    public static final double MAX_NEARBY_RADIUS_METERS = 5_000;
    /** Rider-facing positions are rounded to 4 decimals (~11 m) so exact driver locations are not exposed. */
    private static final double PRIVACY_ROUNDING = 1e4;

    private final DriverStateStore store;
    private final RiderNotifier riders;
    private final List<CityArea> cities;
    private final LocationProperties properties;
    private final Clock clock;
    private final Timer ingestLag;
    private final Counter applied;
    private final Counter notOnline;
    private final Counter outOfOrder;
    private final Counter tooOld;
    private final Counter superseded;
    private final Counter forwarded;

    public LocationService(DriverStateStore store, RiderNotifier riders, LocationProperties properties, Clock clock,
            MeterRegistry meters) {
        this.store = store;
        this.riders = riders;
        this.properties = properties;
        this.cities = properties.cityAreas();
        this.clock = clock;
        this.ingestLag = Timer.builder("location.ingest.lag")
                .description("Time from realtime-gateway receipt to the ping being applied in Redis")
                .publishPercentileHistogram()
                .register(meters);
        this.applied = pings(meters, "applied");
        this.notOnline = pings(meters, "not_online");
        this.outOfOrder = pings(meters, "out_of_order");
        this.tooOld = pings(meters, "too_old");
        this.superseded = pings(meters, "superseded");
        this.forwarded = Counter.builder("location.pings.forwarded")
                .description("Pings of drivers on a trip, forwarded to their rider").register(meters);
    }

    private static Counter pings(MeterRegistry meters, String outcome) {
        return Counter.builder("location.pings").tag("outcome", outcome)
                .description("Location pings processed, by outcome").register(meters);
    }

    // ------------------------------------------------------------------ shifts

    public DriverState goOnline(UUID driverId, @Nullable VehicleType vehicleType, @Nullable GeoPoint position) {
        if (vehicleType == null) {
            throw new ApiException(LocationErrorCode.VEHICLE_NOT_REGISTERED,
                    "Your account has no registered vehicle. Log in again after registering one.");
        }
        if (position == null) {
            throw new ApiException(LocationErrorCode.LOCATION_REQUIRED, "Your current location is required to go online.");
        }
        CityArea city = cityContaining(position).orElseThrow(() -> new ApiException(
                LocationErrorCode.OUTSIDE_SERVICE_AREA, "You can only go online inside a service area."));
        // A driver is on shift in one city at a time: end a shift elsewhere first.
        store.shiftCity(driverId).filter(previous -> !previous.equals(city.id()))
                .ifPresent(previous -> store.goOffline(previous, driverId));
        store.goOnline(city.id(), driverId, vehicleType, position, clock.instant(), properties.maxShift());
        return store.state(city.id(), driverId).orElseThrow();
    }

    /** Idempotent. Refused while the driver is on a trip. */
    public void goOffline(UUID driverId) {
        store.shiftCity(driverId).ifPresent(city -> {
            if (store.goOffline(city, driverId) == DriverStateRedis.GoOfflineResult.REFUSED_ON_TRIP) {
                throw new ApiException(LocationErrorCode.DRIVER_ON_TRIP, "You cannot go offline during a trip.");
            }
        });
    }

    public Optional<DriverState> currentState(UUID driverId) {
        return store.shiftCity(driverId).flatMap(city -> store.state(city, driverId));
    }

    // ------------------------------------------------------------------ ingest

    /**
     * Applies a batch of pings. Only each driver's newest ping in the batch is applied (older ones are superseded
     * anyway), pings older than {@code maxPingAge} are dropped, and the shift city of every driver in the batch is
     * resolved with a single round trip.
     */
    public BatchResult applyPings(List<DriverLocationPing> pings) {
        Instant now = clock.instant();
        Instant oldestAccepted = now.minus(properties.maxPingAge());
        Map<UUID, DriverLocationPing> newest = new HashMap<>();
        int old = 0;
        for (DriverLocationPing ping : pings) {
            if (ping.receivedAt().isBefore(oldestAccepted)) {
                old++;
                continue;
            }
            newest.merge(ping.driverId(), ping, (a, b) -> b.receivedAt().isAfter(a.receivedAt()) ? b : a);
        }
        int supersededCount = pings.size() - old - newest.size();
        Map<UUID, String> shiftCities = newest.isEmpty() ? Map.of() : store.shiftCities(newest.keySet());

        int notOnlineCount = 0;
        List<DriverLocationPing> toApply = new ArrayList<>(newest.size());
        List<DriverStateRedis.LocationCommand> commands = new ArrayList<>(newest.size());
        for (DriverLocationPing ping : newest.values()) {
            String cityId = shiftCities.get(ping.driverId());
            if (cityId == null) {
                notOnlineCount++;
                continue;
            }
            GeoPoint position = GeoPoint.of(ping.lat(), ping.lng());
            boolean inArea = city(cityId).map(c -> c.contains(position)).orElse(false);
            toApply.add(ping);
            commands.add(new DriverStateRedis.LocationCommand(cityId, ping.driverId(), position, ping.receivedAt(), inArea));
        }
        // One shared round trip for the whole batch (newest is one ping per driver, as updateLocations requires).
        List<DriverStateStore.LocationUpdate> updates = store.updateLocations(commands);
        Instant appliedAt = clock.instant();
        int appliedCount = 0;
        int outOfOrderCount = 0;
        for (int i = 0; i < updates.size(); i++) {
            DriverLocationPing ping = toApply.get(i);
            DriverStateStore.LocationUpdate update = updates.get(i);
            switch (update.result()) {
                case APPLIED -> {
                    appliedCount++;
                    ingestLag.record(Duration.between(ping.receivedAt(), appliedAt).abs());
                    if (update.riderId() != null && update.tripId() != null) {
                        riders.driverLocation(update.riderId(), update.tripId(), ping.driverId(),
                                commands.get(i).position(), ping.heading(), ping.receivedAt());
                        forwarded.increment();
                    }
                }
                case NOT_ONLINE -> notOnlineCount++;
                case OUT_OF_ORDER -> outOfOrderCount++;
            }
        }
        applied.increment(appliedCount);
        notOnline.increment(notOnlineCount);
        outOfOrder.increment(outOfOrderCount);
        tooOld.increment(old);
        superseded.increment(supersededCount);
        return new BatchResult(pings.size(), appliedCount, notOnlineCount, outOfOrderCount, old, supersededCount);
    }

    // ------------------------------------------------------------------ nearby

    public record NearbyCars(@Nullable String cityId, List<GeoPoint> cars) {
    }

    /** Approximate positions of available cars near a rider (no driver identities). Outside service areas: none. */
    public NearbyCars nearby(GeoPoint center, VehicleType vehicleType, double radiusMeters, int limit) {
        Optional<CityArea> city = cityContaining(center);
        if (city.isEmpty()) {
            return new NearbyCars(null, List.of());
        }
        double radius = Math.min(radiusMeters, MAX_NEARBY_RADIUS_METERS);
        List<GeoPoint> cars = store.nearby(city.get().id(), vehicleType, center, radius, Math.min(limit, MAX_NEARBY))
                .stream().map(LocationService::roundForPrivacy).toList();
        return new NearbyCars(city.get().id(), cars);
    }

    // ------------------------------------------------------------------ operations

    /**
     * Every on-shift driver of a city with exact positions, for the operations map.
     *
     * @param truncated more than {@link #MAX_OPS_DRIVERS} drivers are on shift; only that many are listed
     */
    public record OpsSnapshot(String cityId, Instant generatedAt, Map<DriverStatus, Long> counts, List<DriverState> drivers,
            boolean truncated) {
    }

    public static final int MAX_OPS_DRIVERS = 20_000;
    /** Snapshots are shared for this long, so any number of operators polling costs one scan per city per TTL. */
    static final Duration OPS_SNAPSHOT_TTL = Duration.ofSeconds(1);

    private final Map<String, OpsSnapshot> opsSnapshots = new ConcurrentHashMap<>();

    public OpsSnapshot opsSnapshot(String cityId) {
        if (city(cityId).isEmpty()) {
            throw new ApiException(LocationErrorCode.UNKNOWN_CITY, "No service area is called '" + cityId + "'.");
        }
        Instant now = clock.instant();
        OpsSnapshot cached = opsSnapshots.get(cityId);
        if (cached != null && !now.isBefore(cached.generatedAt()) && now.isBefore(cached.generatedAt().plus(OPS_SNAPSHOT_TTL))) {
            return cached;
        }
        List<DriverState> drivers = store.cityDrivers(cityId, MAX_OPS_DRIVERS + 1);
        boolean truncated = drivers.size() > MAX_OPS_DRIVERS;
        if (truncated) {
            drivers = drivers.subList(0, MAX_OPS_DRIVERS);
        }
        Map<DriverStatus, Long> counts = new EnumMap<>(DriverStatus.class);
        for (DriverStatus status : DriverStatus.values()) {
            counts.put(status, 0L);
        }
        drivers.forEach(d -> counts.merge(d.status(), 1L, Long::sum));
        OpsSnapshot snapshot = new OpsSnapshot(cityId, now, Map.copyOf(counts), List.copyOf(drivers), truncated);
        opsSnapshots.put(cityId, snapshot);
        return snapshot;
    }

    // ------------------------------------------------------------------ helpers

    public Collection<CityArea> cities() {
        return cities;
    }

    private Optional<CityArea> cityContaining(GeoPoint point) {
        return cities.stream().filter(c -> c.contains(point)).findFirst();
    }

    private Optional<CityArea> city(String id) {
        return cities.stream().filter(c -> c.id().equals(id)).findFirst();
    }

    private static GeoPoint roundForPrivacy(GeoPoint p) {
        return GeoPoint.of(Math.round(p.lat() * PRIVACY_ROUNDING) / PRIVACY_ROUNDING,
                Math.round(p.lng() * PRIVACY_ROUNDING) / PRIVACY_ROUNDING);
    }
}
