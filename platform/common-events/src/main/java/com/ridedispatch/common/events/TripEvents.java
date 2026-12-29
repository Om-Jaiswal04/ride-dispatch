package com.ridedispatch.common.events;

import com.ridedispatch.common.domain.VehicleType;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Payloads of {@link Topics#TRIP_EVENTS} (Kafka key: trip id, so one trip's events stay ordered). Each travels in an
 * {@link EventEnvelope} whose {@code eventType} is the constant below and {@code aggregateId} the trip id. Published by
 * trip-service through its transactional outbox: at-least-once, so consumers must be idempotent.
 */
public final class TripEvents {

    public static final int SCHEMA_VERSION = 1;

    public static final String REQUESTED = "TripRequested";
    public static final String DRIVER_ASSIGNED = "TripDriverAssigned";
    public static final String RETURNED_TO_SEARCHING = "TripReturnedToSearching";
    public static final String DRIVER_ARRIVED = "TripDriverArrived";
    public static final String STARTED = "TripStarted";
    public static final String COMPLETED = "TripCompleted";
    public static final String CANCELLED = "TripCancelled";
    public static final String NO_DRIVER_FOUND = "TripNoDriverFound";

    private TripEvents() {
    }

    public record Location(double lat, double lng) {
    }

    /**
     * A rider asked for a ride: dispatch starts searching; pricing counts it as demand.
     *
     * @param pickupCell H3 resolution-8 cell of the pickup (from the quote); absent in events from before Phase 5
     */
    public record TripRequested(UUID tripId, UUID riderId, String cityId, VehicleType vehicleType, Location pickup,
            Location dropoff, String estimatedFare, String currency, Instant requestedAt, @Nullable String pickupCell) {
    }

    public record TripDriverAssigned(UUID tripId, UUID riderId, UUID driverId, String cityId, Instant assignedAt) {
    }

    /** The assigned driver cancelled before arrival: search again (excluding that driver is dispatch's concern). */
    public record TripReturnedToSearching(UUID tripId, UUID riderId, UUID previousDriverId, String cityId,
            VehicleType vehicleType, Location pickup, Instant at) {
    }

    public record TripDriverArrived(UUID tripId, UUID riderId, UUID driverId, String cityId, Instant at) {
    }

    public record TripStarted(UUID tripId, UUID riderId, UUID driverId, String cityId, Instant at) {
    }

    public record TripCompleted(UUID tripId, UUID riderId, UUID driverId, String cityId, String finalFare, String currency,
            Instant at) {
    }

    /**
     * @param previousStatus  status before cancelling — tells dispatch whether a driver must be released
     * @param cancellationFee charged to the rider (late rider cancellation), with {@code currency}; absent otherwise
     */
    public record TripCancelled(UUID tripId, UUID riderId, @Nullable UUID driverId, String cityId, String cancelledBy,
            @Nullable String reason, String previousStatus, Instant at, @Nullable String cancellationFee,
            @Nullable String currency) {
    }

    public record TripNoDriverFound(UUID tripId, UUID riderId, String cityId, Instant at) {
    }
}
