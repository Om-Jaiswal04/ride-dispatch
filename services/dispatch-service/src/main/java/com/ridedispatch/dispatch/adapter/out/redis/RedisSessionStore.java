package com.ridedispatch.dispatch.adapter.out.redis;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.dispatch.application.DispatchSession;
import com.ridedispatch.dispatch.application.SessionStore;
import com.ridedispatch.driverstate.DriverStateRedis;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

/**
 * Sessions in Redis, tagged by city like the driver keys: {@code dsess:{city}:<trip>} (hash),
 * {@code dsess:{city}:<trip>:tried} (set), {@code dispatch:due:{city}} (zset), {@code dlock:{city}:<trip>} (lock).
 */
@Repository
class RedisSessionStore implements SessionStore {

    private static final Duration SESSION_TTL = Duration.ofMinutes(15);
    private static final Duration LOCK_TTL = Duration.ofSeconds(15);
    private static final Duration LOCK_WAIT = Duration.ofSeconds(5);

    // Read once (DriverStateRedis.source): a Resource-backed script re-checks the file on every call.
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final RedisScript<List<String>> CLAIM_DUE = (RedisScript) RedisScript.of(
            DriverStateRedis.source("dispatch/claim-due.lua"), List.class);
    private static final RedisScript<Long> UNLOCK = RedisScript.of(DriverStateRedis.source("dispatch/unlock.lua"), Long.class);

    private final StringRedisTemplate redis;

    RedisSessionStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static String sessionKey(String city, UUID trip) {
        return "dsess:{" + city + "}:" + trip;
    }

    private static String triedKey(String city, UUID trip) {
        return sessionKey(city, trip) + ":tried";
    }

    private static String dueKey(String city) {
        return "dispatch:due:{" + city + "}";
    }

    private static String lockKey(String city, UUID trip) {
        return "dlock:{" + city + "}:" + trip;
    }

    @Override
    public void rememberTrace(String city, UUID tripId, @org.jspecify.annotations.Nullable String traceparent) {
        if (traceparent != null) {
            redis.opsForHash().put(sessionKey(city, tripId), "trace", traceparent);   // dies with the session hash
        }
    }

    @Override
    public @org.jspecify.annotations.Nullable String trace(String city, UUID tripId) {
        Object value = redis.opsForHash().get(sessionKey(city, tripId), "trace");
        return value == null ? null : value.toString();
    }

    @Override
    public boolean createIfAbsent(DispatchSession s, Set<UUID> excludedDrivers) {
        Boolean created = redis.opsForHash().putIfAbsent(sessionKey(s.cityId(), s.tripId()), "status", s.status().name());
        if (!Boolean.TRUE.equals(created)) {
            return false;
        }
        save(s);
        if (!excludedDrivers.isEmpty()) {
            redis.opsForSet().add(triedKey(s.cityId(), s.tripId()), excludedDrivers.stream().map(UUID::toString).toArray(String[]::new));
            redis.expire(triedKey(s.cityId(), s.tripId()), SESSION_TTL);
        }
        return true;
    }

    @Override
    public Optional<DispatchSession> load(String city, UUID tripId) {
        Map<Object, Object> h = redis.opsForHash().entries(sessionKey(city, tripId));
        if (h.isEmpty() || !h.containsKey("riderId")) {
            return Optional.empty();
        }
        return Optional.of(new DispatchSession(tripId, city,
                UUID.fromString(str(h, "riderId")),
                VehicleType.valueOf(str(h, "vt")),
                GeoPoint.of(Double.parseDouble(str(h, "lat")), Double.parseDouble(str(h, "lng"))),
                Instant.ofEpochMilli(Long.parseLong(str(h, "requestedAt"))),
                Instant.ofEpochMilli(Long.parseLong(str(h, "deadline"))),
                Integer.parseInt(str(h, "ring")),
                DispatchSession.Status.valueOf(str(h, "status")),
                uuidOrNull(h.get("offerId")),
                uuidOrNull(h.get("driverId")),
                Integer.parseInt(str(h, "offersMade"))));
    }

    @Override
    public void save(DispatchSession s) {
        String key = sessionKey(s.cityId(), s.tripId());
        Map<String, String> fields = new HashMap<>();
        fields.put("riderId", s.riderId().toString());
        fields.put("vt", s.vehicleType().name());
        fields.put("lat", Double.toString(s.pickup().lat()));
        fields.put("lng", Double.toString(s.pickup().lng()));
        fields.put("requestedAt", Long.toString(s.requestedAt().toEpochMilli()));
        fields.put("deadline", Long.toString(s.deadline().toEpochMilli()));
        fields.put("ring", Integer.toString(s.ring()));
        fields.put("status", s.status().name());
        fields.put("offersMade", Integer.toString(s.offersMade()));
        redis.opsForHash().putAll(key, fields);
        if (s.offerId() == null) {
            redis.opsForHash().delete(key, "offerId");
        } else {
            redis.opsForHash().put(key, "offerId", s.offerId().toString());
        }
        if (s.driverId() == null) {
            redis.opsForHash().delete(key, "driverId");
        } else {
            redis.opsForHash().put(key, "driverId", s.driverId().toString());
        }
        redis.expire(key, SESSION_TTL);
    }

    @Override
    public boolean delete(String city, UUID tripId) {
        Long removed = redis.delete(List.of(sessionKey(city, tripId), triedKey(city, tripId)));
        return removed != null && removed > 0;
    }

    @Override
    public Set<UUID> tried(String city, UUID tripId) {
        Set<String> members = redis.opsForSet().members(triedKey(city, tripId));
        Set<UUID> result = new HashSet<>();
        if (members != null) {
            members.forEach(m -> result.add(UUID.fromString(m)));
        }
        return result;
    }

    @Override
    public void addTried(String city, UUID tripId, UUID driverId) {
        redis.opsForSet().add(triedKey(city, tripId), driverId.toString());
        redis.expire(triedKey(city, tripId), SESSION_TTL);
    }

    @Override
    public void scheduleAt(String city, UUID tripId, Instant at) {
        redis.opsForZSet().add(dueKey(city), tripId.toString(), at.toEpochMilli());
    }

    @Override
    public void unschedule(String city, UUID tripId) {
        redis.opsForZSet().remove(dueKey(city), tripId.toString());
    }

    @Override
    public List<UUID> claimDue(String city, Instant now, Duration lease, int limit) {
        List<String> claimed = redis.execute(CLAIM_DUE, List.of(dueKey(city)), Long.toString(now.toEpochMilli()),
                Long.toString(lease.toMillis()), Integer.toString(limit));
        return claimed == null ? List.of() : claimed.stream().map(UUID::fromString).toList();
    }

    @Override
    public <T> T withLock(String city, UUID tripId, Supplier<T> action) {
        String key = lockKey(city, tripId);
        String owner = UUID.randomUUID().toString();
        long deadline = System.nanoTime() + LOCK_WAIT.toNanos();
        while (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, owner, LOCK_TTL))) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("session " + tripId + " is busy");
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted waiting for session lock", e);
            }
        }
        try {
            return action.get();
        } finally {
            redis.execute(UNLOCK, List.of(key), owner);
        }
    }

    private static String str(Map<Object, Object> h, String field) {
        Object v = h.get(field);
        if (v == null) {
            throw new IllegalStateException("session field missing: " + field);
        }
        return (String) v;
    }

    private static @Nullable UUID uuidOrNull(@Nullable Object v) {
        return v == null ? null : UUID.fromString((String) v);
    }
}
