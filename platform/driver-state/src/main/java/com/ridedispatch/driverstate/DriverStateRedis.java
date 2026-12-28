package com.ridedispatch.driverstate;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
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
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.data.redis.domain.geo.GeoShape;

/**
 * Typed access to live driver state. Every mutation is one Lua script (atomic); Spring's executor uses EVALSHA and
 * falls back to EVAL when Redis has lost its script cache. Thread-safe.
 */
public class DriverStateRedis {

    public enum UpdateResult { APPLIED, NOT_ONLINE, OUT_OF_ORDER }

    /**
     * Outcome of a ping. {@code tripId} and {@code riderId} are set when the ping was applied to a driver who is
     * ON_TRIP: that rider is watching the car.
     */
    public record LocationUpdate(UpdateResult result, @Nullable UUID tripId, @Nullable UUID riderId) {

        static LocationUpdate parse(String raw) {
            if (raw.startsWith("APPLIED:")) {
                String[] parts = raw.split(":");
                return new LocationUpdate(UpdateResult.APPLIED, UUID.fromString(parts[1]), UUID.fromString(parts[2]));
            }
            return new LocationUpdate(UpdateResult.valueOf(raw), null, null);
        }
    }

    public enum GoOfflineResult { ENDED, WAS_NOT_ONLINE, REFUSED_ON_TRIP }

    public enum OfferOutcome { OK, UNKNOWN, NOT_YOURS, CLOSED, DRIVER_GONE }

    /** @param tripId set when {@code outcome == OK} */
    public record OfferResult(OfferOutcome outcome, @Nullable UUID tripId) {
    }

    public enum ConfirmResult { ON_TRIP, NOT_ON_SHIFT, COMMITTED_ELSEWHERE }

    /** A candidate from a nearby search. */
    public record Nearby(UUID driverId, GeoPoint position, double distanceMeters) {
    }

    /** An offer whose deadline passed, as stored in the expiry queue. */
    public record DueOffer(UUID offerId, UUID driverId) {
    }

    public record Offer(UUID offerId, UUID tripId, UUID driverId, String state, Instant expiresAt) {
    }

    private static final RedisScript<Long> GO_ONLINE = longScript("go-online");
    private static final RedisScript<Long> GO_OFFLINE = longScript("go-offline");
    private static final RedisScript<String> UPDATE_LOCATION = stringScript("update-location");
    private static final RedisScript<Long> MARK_STALE = longScript("mark-stale");
    private static final RedisScript<Long> ACQUIRE_LEASE = longScript("acquire-lease");
    private static final RedisScript<Long> RESERVE_DRIVER = longScript("reserve-driver");
    private static final RedisScript<String> ACCEPT_OFFER = stringScript("accept-offer");
    private static final RedisScript<String> DECLINE_OFFER = stringScript("decline-offer");
    private static final RedisScript<String> EXPIRE_OFFER = stringScript("expire-offer");
    private static final RedisScript<Long> CONFIRM_ON_TRIP = longScript("confirm-on-trip");
    private static final RedisScript<Long> RELEASE_DRIVER = longScript("release-driver");

    private final StringRedisTemplate redis;

    public DriverStateRedis(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static RedisScript<Long> longScript(String name) {
        return RedisScript.of(new ClassPathResource("driverstate/" + name + ".lua"), Long.class);
    }

    private static RedisScript<String> stringScript(String name) {
        return RedisScript.of(new ClassPathResource("driverstate/" + name + ".lua"), String.class);
    }

    // ------------------------------------------------------------------ shifts (location-service)

    /** @return {@code false} if the driver kept an existing OFFERED/ON_TRIP commitment (position refreshed only) */
    public boolean goOnline(String city, UUID driverId, VehicleType type, GeoPoint position, Instant at, Duration maxShift) {
        Long result = redis.execute(GO_ONLINE, DriverKeys.driverScriptKeys(city, driverId), driverId.toString(), type.name(),
                coordinate(position.lat()), coordinate(position.lng()), millis(at), Long.toString(maxShift.toMillis()));
        redis.opsForValue().set(DriverKeys.shift(driverId), city, maxShift);
        return Long.valueOf(1).equals(result);
    }

    public GoOfflineResult goOffline(String city, UUID driverId) {
        long result = Objects.requireNonNull(redis.execute(GO_OFFLINE, DriverKeys.driverScriptKeys(city, driverId), driverId.toString()));
        if (result == -1) {
            return GoOfflineResult.REFUSED_ON_TRIP;
        }
        redis.delete(DriverKeys.shift(driverId));
        return result == 1 ? GoOfflineResult.ENDED : GoOfflineResult.WAS_NOT_ONLINE;
    }

    public Optional<String> shiftCity(UUID driverId) {
        return Optional.ofNullable(redis.opsForValue().get(DriverKeys.shift(driverId)));
    }

    /** One round trip for many drivers; drivers not on shift are absent. */
    public Map<UUID, String> shiftCities(Collection<UUID> driverIds) {
        List<UUID> ids = new ArrayList<>(driverIds);
        List<String> cities = redis.opsForValue().multiGet(ids.stream().map(DriverKeys::shift).toList());
        Map<UUID, String> result = new HashMap<>();
        if (cities != null) {
            for (int i = 0; i < ids.size(); i++) {
                if (cities.get(i) != null) {
                    result.put(ids.get(i), cities.get(i));
                }
            }
        }
        return result;
    }

    public Optional<DriverState> state(String city, UUID driverId) {
        Map<Object, Object> h = redis.opsForHash().entries(DriverKeys.driver(city, driverId));
        return h.isEmpty() ? Optional.empty() : Optional.of(toState(city, driverId, h));
    }

    /**
     * Every on-shift driver of a city (any status), up to {@code limit}: one SCAN over the city's driver keys, then
     * HGETALL pipelined in batches. For operations views, not for the dispatch hot path. A key that disappears
     * between the SCAN and the read (driver went offline) is skipped.
     */
    public List<DriverState> cityDrivers(String city, int limit) {
        List<String> keys = new ArrayList<>();
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(DriverKeys.driverPattern(city)).count(1_000).build())) {
            while (cursor.hasNext() && keys.size() < limit) {
                keys.add(cursor.next());
            }
        }
        List<DriverState> drivers = new ArrayList<>(keys.size());
        for (int from = 0; from < keys.size(); from += 500) {
            List<String> batch = keys.subList(from, Math.min(from + 500, keys.size()));
            List<Object> hashes = redis.executePipelined((RedisCallback<Object>) connection -> {
                for (String key : batch) {
                    connection.hashCommands().hGetAll(key.getBytes(StandardCharsets.UTF_8));
                }
                return null;
            });
            for (int i = 0; i < batch.size(); i++) {
                if (hashes.get(i) instanceof Map<?, ?> h && !h.isEmpty()) {
                    String key = batch.get(i);
                    drivers.add(toState(city, UUID.fromString(key.substring(key.lastIndexOf(':') + 1)), h));
                }
            }
        }
        return drivers;
    }

    private static DriverState toState(String city, UUID driverId, Map<?, ?> h) {
        return new DriverState(
                city,
                driverId,
                DriverStatus.valueOf((String) h.get("status")),
                VehicleType.valueOf((String) h.get("vt")),
                GeoPoint.of(Double.parseDouble((String) h.get("lat")), Double.parseDouble((String) h.get("lng"))),
                Instant.ofEpochMilli(Long.parseLong((String) h.get("ts"))),
                Instant.ofEpochMilli(Long.parseLong((String) h.get("since"))),
                uuidOrNull(h.get("offerId")),
                uuidOrNull(h.get("tripId")),
                uuidOrNull(h.get("riderId")));
    }

    public LocationUpdate updateLocation(String city, UUID driverId, GeoPoint position, Instant receivedAt, boolean inServiceArea) {
        return LocationUpdate.parse(Objects.requireNonNull(redis.execute(UPDATE_LOCATION, DriverKeys.driverScriptKeys(city, driverId),
                driverId.toString(), coordinate(position.lat()), coordinate(position.lng()), millis(receivedAt),
                inServiceArea ? "1" : "0")));
    }

    public List<UUID> staleCandidates(String city, Instant cutoff, int limit) {
        Set<String> ids = redis.opsForZSet().rangeByScore(DriverKeys.seen(city), Double.NEGATIVE_INFINITY, cutoff.toEpochMilli(), 0, limit);
        return ids == null ? List.of() : ids.stream().map(UUID::fromString).toList();
    }

    public boolean markStale(String city, UUID driverId, Instant cutoff, Instant now) {
        return Long.valueOf(1).equals(redis.execute(MARK_STALE, DriverKeys.driverScriptKeys(city, driverId),
                driverId.toString(), millis(cutoff), millis(now)));
    }

    public long availableCount(String city, VehicleType type) {
        Long size = redis.opsForZSet().zCard(DriverKeys.geo(city, type));
        return size == null ? 0 : size;
    }

    /** AVAILABLE drivers of a type within the radius, nearest first. */
    public List<Nearby> nearby(String city, VehicleType type, GeoPoint center, double radiusMeters, int limit) {
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = redis.opsForGeo().search(
                DriverKeys.geo(city, type),
                GeoReference.fromCoordinate(new Point(center.lng(), center.lat())),
                GeoShape.byRadius(new Distance(radiusMeters, RedisGeoCommands.DistanceUnit.METERS)),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeCoordinates().includeDistance()
                        .sortAscending().limit(limit));
        List<Nearby> found = new ArrayList<>();
        if (results != null) {
            results.forEach(r -> {
                Point p = r.getContent().getPoint();
                if (p != null) {
                    found.add(new Nearby(UUID.fromString(r.getContent().getName()), GeoPoint.of(p.getY(), p.getX()),
                            r.getDistance().getValue()));
                }
            });
        }
        return found;
    }

    public boolean tryAcquireLease(String name, String owner, Duration ttl) {
        return Long.valueOf(1).equals(redis.execute(ACQUIRE_LEASE, List.of(DriverKeys.lease(name)), owner,
                Long.toString(ttl.toMillis())));
    }

    // ------------------------------------------------------------------ offers & trips (dispatch-service)

    /**
     * Atomically reserves an AVAILABLE driver whose last ping is after {@code freshCutoff} and creates a PENDING offer
     * that expires at {@code expiresAt}.
     */
    public boolean reserve(String city, UUID driverId, UUID tripId, UUID offerId, Instant expiresAt, Instant freshCutoff, Instant now) {
        Duration keep = Duration.between(now, expiresAt).plusMinutes(10);   // offer hash outlives its deadline for audit/idempotency
        return Long.valueOf(1).equals(redis.execute(RESERVE_DRIVER, DriverKeys.offerScriptKeys(city, driverId, offerId),
                driverId.toString(), tripId.toString(), offerId.toString(), millis(expiresAt),
                Long.toString(keep.toMillis()), millis(freshCutoff), millis(now)));
    }

    public OfferResult accept(String city, UUID driverId, UUID offerId, Instant now) {
        return offerResult(redis.execute(ACCEPT_OFFER, DriverKeys.offerScriptKeys(city, driverId, offerId),
                driverId.toString(), offerId.toString(), millis(now)));
    }

    public OfferResult decline(String city, UUID driverId, UUID offerId, Instant freshCutoff) {
        return offerResult(redis.execute(DECLINE_OFFER, DriverKeys.offerScriptKeys(city, driverId, offerId),
                driverId.toString(), offerId.toString(), millis(freshCutoff)));
    }

    /** @return the offer's trip if this call expired it */
    public Optional<UUID> expire(String city, DueOffer offer, Instant now, Instant freshCutoff) {
        String tripId = redis.execute(EXPIRE_OFFER, DriverKeys.offerScriptKeys(city, offer.driverId(), offer.offerId()),
                offer.driverId().toString(), offer.offerId().toString(), millis(now), millis(freshCutoff));
        return tripId == null || tripId.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(tripId));
    }

    /** Offers whose deadline is at or before {@code now} (the expiry scripts re-check, so stale reads are harmless). */
    public List<DueOffer> dueOffers(String city, Instant now, int limit) {
        Set<String> members = redis.opsForZSet().rangeByScore(DriverKeys.offerExpiry(city), Double.NEGATIVE_INFINITY, now.toEpochMilli(), 0, limit);
        if (members == null) {
            return List.of();
        }
        return members.stream().map(m -> {
            int bar = m.indexOf('|');
            return new DueOffer(UUID.fromString(m.substring(0, bar)), UUID.fromString(m.substring(bar + 1)));
        }).toList();
    }

    public Optional<Offer> offer(String city, UUID offerId) {
        Map<Object, Object> h = redis.opsForHash().entries(DriverKeys.offer(city, offerId));
        if (h.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Offer(offerId, UUID.fromString((String) h.get("tripId")), UUID.fromString((String) h.get("driverId")),
                (String) h.get("state"), Instant.ofEpochMilli(Long.parseLong((String) h.get("expiresAt")))));
    }

    /** @param riderId the trip's rider, who receives the driver's position until the driver is released */
    public ConfirmResult confirmOnTrip(String city, UUID driverId, UUID tripId, UUID riderId) {
        long r = Objects.requireNonNull(redis.execute(CONFIRM_ON_TRIP, DriverKeys.driverScriptKeys(city, driverId),
                driverId.toString(), tripId.toString(), riderId.toString()));
        return r == 1 ? ConfirmResult.ON_TRIP : r == 0 ? ConfirmResult.NOT_ON_SHIFT : ConfirmResult.COMMITTED_ELSEWHERE;
    }

    public boolean release(String city, UUID driverId, UUID tripId, Instant freshCutoff) {
        return Long.valueOf(1).equals(redis.execute(RELEASE_DRIVER, DriverKeys.driverScriptKeys(city, driverId),
                driverId.toString(), tripId.toString(), millis(freshCutoff)));
    }

    // ------------------------------------------------------------------ helpers

    private static OfferResult offerResult(@Nullable String raw) {
        String r = Objects.requireNonNull(raw);
        if (r.startsWith("OK:")) {
            return new OfferResult(OfferOutcome.OK, UUID.fromString(r.substring(3)));
        }
        return new OfferResult(OfferOutcome.valueOf(r), null);
    }

    private static @Nullable UUID uuidOrNull(@Nullable Object value) {
        return value == null ? null : UUID.fromString((String) value);
    }

    private static String millis(Instant instant) {
        return Long.toString(instant.toEpochMilli());
    }

    /** Plain decimal (never scientific notation), accepted by Lua tonumber and GEOADD. */
    private static String coordinate(double value) {
        return BigDecimal.valueOf(value).toPlainString();
    }
}
