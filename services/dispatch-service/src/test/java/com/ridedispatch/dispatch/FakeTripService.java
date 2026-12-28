package com.ridedispatch.dispatch;

import com.ridedispatch.dispatch.application.TripCommands;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory trip-service with the real invariants: a trip is assigned at most once (first driver wins, retries with the
 * same driver succeed), a driver has at most one active trip (DRIVER_BUSY), cancelled trips refuse everything.
 */
final class FakeTripService implements TripCommands {

    final Map<UUID, UUID> assignedDriverByTrip = new HashMap<>();
    final Map<UUID, UUID> activeTripByDriver = new HashMap<>();
    final Set<UUID> noDriverFound = new HashSet<>();
    final Set<UUID> cancelled = new HashSet<>();
    int driverBusyAnswers;
    int assignCalls;
    /** When set, answers UNAVAILABLE; if {@code applyWhileUnavailable}, the assignment still happens (ambiguous). */
    volatile boolean unavailable;
    volatile boolean applyWhileUnavailable;

    synchronized void reset() {
        assignedDriverByTrip.clear();
        activeTripByDriver.clear();
        noDriverFound.clear();
        cancelled.clear();
        driverBusyAnswers = 0;
        assignCalls = 0;
        unavailable = false;
        applyWhileUnavailable = false;
    }

    @Override
    public synchronized Result assign(UUID tripId, UUID driverId) {
        assignCalls++;
        if (unavailable && !applyWhileUnavailable) {
            return Result.UNAVAILABLE;
        }
        Result result = apply(tripId, driverId);
        return unavailable ? Result.UNAVAILABLE : result;
    }

    private Result apply(UUID tripId, UUID driverId) {
        if (cancelled.contains(tripId) || noDriverFound.contains(tripId)) {
            return Result.REJECTED;
        }
        UUID current = assignedDriverByTrip.get(tripId);
        if (current != null) {
            return current.equals(driverId) ? Result.OK : Result.REJECTED;
        }
        if (activeTripByDriver.containsKey(driverId)) {
            driverBusyAnswers++;
            return Result.DRIVER_BUSY;
        }
        assignedDriverByTrip.put(tripId, driverId);
        activeTripByDriver.put(driverId, tripId);
        return Result.OK;
    }

    @Override
    public synchronized Result noDriverFound(UUID tripId) {
        if (unavailable) {
            return Result.UNAVAILABLE;
        }
        if (assignedDriverByTrip.containsKey(tripId) || cancelled.contains(tripId)) {
            return Result.REJECTED;
        }
        noDriverFound.add(tripId);
        return Result.OK;
    }

    synchronized void cancel(UUID tripId) {
        cancelled.add(tripId);
        UUID driver = assignedDriverByTrip.remove(tripId);
        if (driver != null) {
            activeTripByDriver.remove(driver);
        }
    }

    /** The trip ended: its driver may take another (the assignment itself stays on record). */
    synchronized void complete(UUID tripId) {
        activeTripByDriver.values().remove(tripId);
    }

    synchronized int settled() {
        return assignedDriverByTrip.size() + noDriverFound.size();
    }
}
