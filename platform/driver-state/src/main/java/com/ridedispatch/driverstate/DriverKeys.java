package com.ridedispatch.driverstate;

import com.ridedispatch.common.domain.VehicleType;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Redis key schema (docs/PLAN.md §5.3). {@code {city}} is a Redis Cluster hash tag: every key of one city lives in one
 * slot, so a script can touch the driver, the GEO index and an offer atomically.
 */
public final class DriverKeys {

    private DriverKeys() {
    }

    public static String driver(String city, UUID driverId) {
        return "drv:{" + city + "}:" + driverId;
    }

    /** SCAN pattern for every driver hash of a city. */
    static String driverPattern(String city) {
        return "drv:{" + city + "}:*";
    }

    public static String seen(String city) {
        return "seen:{" + city + "}";
    }

    public static String geo(String city, VehicleType type) {
        return "geo:{" + city + "}:" + type.name();
    }

    public static String offer(String city, UUID offerId) {
        return "offer:{" + city + "}:" + offerId;
    }

    public static String offerExpiry(String city) {
        return "offers:expiry:{" + city + "}";
    }

    /** Global routing index: driver → city of the current shift (deliberately outside any hash tag). */
    public static String shift(UUID driverId) {
        return "shift:" + driverId;
    }

    public static String lease(String name) {
        return "lease:" + name;
    }

    /** KEYS layout shared by all driver scripts: driver hash, seen zset, GEO per vehicle type (3..5). */
    static List<String> driverScriptKeys(String city, UUID driverId) {
        return List.of(driver(city, driverId), seen(city),
                geo(city, VehicleType.ECONOMY), geo(city, VehicleType.PREMIUM), geo(city, VehicleType.XL));
    }

    /** Driver layout plus the offer hash (6) and the offer expiry zset (7). */
    static List<String> offerScriptKeys(String city, UUID driverId, UUID offerId) {
        List<String> keys = new ArrayList<>(driverScriptKeys(city, driverId));
        keys.add(offer(city, offerId));
        keys.add(offerExpiry(city));
        return List.copyOf(keys);
    }
}
