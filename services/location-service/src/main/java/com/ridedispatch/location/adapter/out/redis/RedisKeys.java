package com.ridedispatch.location.adapter.out.redis;

import com.ridedispatch.common.domain.VehicleType;
import java.util.List;
import java.util.UUID;

/**
 * Redis key schema for live driver state (docs/PLAN.md §5.3). {@code {city}} is a cluster hash tag: all keys of one
 * city live in one slot, so a Lua script may touch any of them atomically.
 */
final class RedisKeys {

    private RedisKeys() {
    }

    static String driver(String city, UUID driverId) {
        return "drv:{" + city + "}:" + driverId;
    }

    static String seen(String city) {
        return "seen:{" + city + "}";
    }

    static String geo(String city, VehicleType type) {
        return "geo:{" + city + "}:" + type.name();
    }

    /** Global routing index: driver → city of the current shift (outside any hash tag on purpose). */
    static String shift(UUID driverId) {
        return "shift:" + driverId;
    }

    static String lease(String name) {
        return "lease:" + name;
    }

    /** KEYS layout shared by every script: driver hash, seen zset, then one GEO key per vehicle type. */
    static List<String> scriptKeys(String city, UUID driverId) {
        return List.of(driver(city, driverId), seen(city),
                geo(city, VehicleType.ECONOMY), geo(city, VehicleType.PREMIUM), geo(city, VehicleType.XL));
    }
}
