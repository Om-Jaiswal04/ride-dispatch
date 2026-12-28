package com.ridedispatch.location.adapter.out.redis;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.location.application.DriverStateStore;
import com.ridedispatch.location.domain.DriverState;
import com.ridedispatch.location.domain.DriverStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.data.redis.domain.geo.GeoShape;
import org.springframework.stereotype.Repository;

/**
 * Redis implementation of the live driver state. Mutations go through Lua scripts (atomic per call); Spring's script
 * executor uses EVALSHA and falls back to EVAL if Redis lost its script cache (e.g. after a restart).
 *
 * <p>One round trip per ping for now; pipelining is a measured Phase 8 optimization.
 */
@Repository
class RedisDriverStateStore implements DriverStateStore {

    private static final RedisScript<Long> GO_ONLINE = script("go-online");
    private static final RedisScript<Long> GO_OFFLINE = script("go-offline");
    private static final RedisScript<Long> UPDATE_LOCATION = script("update-location");
    private static final RedisScript<Long> MARK_STALE = script("mark-stale");
    private static final RedisScript<Long> ACQUIRE_LEASE = script("acquire-lease");

    private final StringRedisTemplate redis;

    RedisDriverStateStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static RedisScript<Long> script(String name) {
        return RedisScript.of(new ClassPathResource("redis/" + name + ".lua"), Long.class);
    }

    @Override
    public void goOnline(String cityId, UUID driverId, VehicleType vehicleType, GeoPoint position, Instant at, Duration maxShift) {
        redis.execute(GO_ONLINE, RedisKeys.scriptKeys(cityId, driverId), driverId.toString(), vehicleType.name(),
                coordinate(position.lat()), coordinate(position.lng()), millis(at), Long.toString(maxShift.toMillis()));
        redis.opsForValue().set(RedisKeys.shift(driverId), cityId, maxShift);
    }

    @Override
    public boolean goOffline(String cityId, UUID driverId) {
        Long existed = redis.execute(GO_OFFLINE, RedisKeys.scriptKeys(cityId, driverId), driverId.toString());
        redis.delete(RedisKeys.shift(driverId));
        return Long.valueOf(1).equals(existed);
    }

    @Override
    public Optional<String> shiftCity(UUID driverId) {
        return Optional.ofNullable(redis.opsForValue().get(RedisKeys.shift(driverId)));
    }

    @Override
    public Map<UUID, String> shiftCities(Collection<UUID> driverIds) {
        List<UUID> ids = new ArrayList<>(driverIds);
        List<String> cities = redis.opsForValue().multiGet(ids.stream().map(RedisKeys::shift).toList());
        Map<UUID, String> result = new HashMap<>();
        if (cities != null) {
            for (int i = 0; i < ids.size(); i++) {
                String city = cities.get(i);
                if (city != null) {
                    result.put(ids.get(i), city);
                }
            }
        }
        return result;
    }

    @Override
    public Optional<DriverState> state(String cityId, UUID driverId) {
        Map<Object, Object> hash = redis.opsForHash().entries(RedisKeys.driver(cityId, driverId));
        if (hash.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new DriverState(
                cityId,
                DriverStatus.valueOf((String) hash.get("status")),
                VehicleType.valueOf((String) hash.get("vt")),
                GeoPoint.of(Double.parseDouble((String) hash.get("lat")), Double.parseDouble((String) hash.get("lng"))),
                Instant.ofEpochMilli(Long.parseLong((String) hash.get("ts"))),
                Instant.ofEpochMilli(Long.parseLong((String) hash.get("since")))));
    }

    @Override
    public UpdateResult updateLocation(String cityId, UUID driverId, GeoPoint position, Instant receivedAt, boolean inServiceArea) {
        Long result = redis.execute(UPDATE_LOCATION, RedisKeys.scriptKeys(cityId, driverId), driverId.toString(),
                coordinate(position.lat()), coordinate(position.lng()), millis(receivedAt), inServiceArea ? "1" : "0");
        long r = Objects.requireNonNull(result);
        if (r == 1) {
            return UpdateResult.APPLIED;
        }
        return r == 0 ? UpdateResult.NOT_ONLINE : UpdateResult.OUT_OF_ORDER;
    }

    @Override
    public List<UUID> staleCandidates(String cityId, Instant cutoff, int limit) {
        Set<String> ids = redis.opsForZSet().rangeByScore(RedisKeys.seen(cityId),
                Double.NEGATIVE_INFINITY, cutoff.toEpochMilli(), 0, limit);
        return ids == null ? List.of() : ids.stream().map(UUID::fromString).toList();
    }

    @Override
    public boolean markStale(String cityId, UUID driverId, Instant cutoff) {
        Long result = redis.execute(MARK_STALE, RedisKeys.scriptKeys(cityId, driverId), driverId.toString(), millis(cutoff));
        return Long.valueOf(1).equals(result);
    }

    @Override
    public List<GeoPoint> nearby(String cityId, VehicleType vehicleType, GeoPoint center, double radiusMeters, int limit) {
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = redis.opsForGeo().search(
                RedisKeys.geo(cityId, vehicleType),
                GeoReference.fromCoordinate(new Point(center.lng(), center.lat())),
                GeoShape.byRadius(new Distance(radiusMeters, RedisGeoCommands.DistanceUnit.METERS)),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeCoordinates().sortAscending().limit(limit));
        if (results == null) {
            return List.of();
        }
        List<GeoPoint> points = new ArrayList<>();
        results.forEach(r -> {
            Point p = r.getContent().getPoint();
            if (p != null) {
                points.add(GeoPoint.of(p.getY(), p.getX()));
            }
        });
        return points;
    }

    @Override
    public long availableCount(String cityId, VehicleType vehicleType) {
        Long size = redis.opsForZSet().zCard(RedisKeys.geo(cityId, vehicleType));
        return size == null ? 0 : size;
    }

    @Override
    public boolean tryAcquireLease(String name, String owner, Duration ttl) {
        Long result = redis.execute(ACQUIRE_LEASE, List.of(RedisKeys.lease(name)), owner, Long.toString(ttl.toMillis()));
        return Long.valueOf(1).equals(result);
    }

    private static String millis(Instant instant) {
        return Long.toString(instant.toEpochMilli());
    }

    /** Plain decimal (never scientific notation), which Lua's tonumber and GEOADD both accept. */
    private static String coordinate(double value) {
        return java.math.BigDecimal.valueOf(value).toPlainString();
    }
}
