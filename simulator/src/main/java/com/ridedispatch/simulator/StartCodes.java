package com.ridedispatch.simulator;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stands in for the rider telling the driver the 4-digit start code at pickup. The simulated rider publishes the code
 * it sees in {@code GET /rides/{id}} (only riders ever receive it); the simulated driver reads it on arrival.
 */
final class StartCodes {

    private final Map<String, String> byTrip = new ConcurrentHashMap<>();

    void publish(String tripId, String code) {
        byTrip.put(tripId, code);
    }

    Optional<String> lookup(String tripId) {
        return Optional.ofNullable(byTrip.get(tripId));
    }

    void forget(String tripId) {
        byTrip.remove(tripId);
    }
}
