package com.ridedispatch.trip.application;

import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.trip.domain.Trip;
import com.ridedispatch.trip.domain.TripStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Commands from dispatch (synchronous, ADR-0007): they need an authoritative yes/no right away, because a driver is
 * waiting on the answer. All are idempotent — dispatch retries on timeouts, and a retry of a command that already
 * succeeded must answer "success", not "conflict".
 */
@Service
public class TripCommandService {

    private static final Logger log = LoggerFactory.getLogger(TripCommandService.class);
    private static final int ATTEMPTS = 3;

    private final TripRepository trips;
    private final TripStore store;
    private final TripPolicy policy;
    private final Clock clock;
    private final TransactionTemplate tx;

    public TripCommandService(TripRepository trips, TripStore store, TripPolicy policy, Clock clock,
            PlatformTransactionManager transactionManager) {
        this.trips = trips;
        this.store = store;
        this.policy = policy;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * Assigns {@code driverId}. Same driver already assigned → success (retry). Trip no longer SEARCHING (e.g. the rider
     * cancelled) → {@link TripErrorCode#TRIP_NOT_ASSIGNABLE}; driver already on another active trip →
     * {@link TripErrorCode#DRIVER_BUSY} (the database's unique index is the final word).
     */
    public Trip assignDriver(UUID tripId, UUID driverId) {
        return withRetries(tripId, trip -> {
            if (trip.status() == TripStatus.DRIVER_ASSIGNED && driverId.equals(trip.driverId())) {
                return trip;
            }
            if (trip.status() != TripStatus.SEARCHING) {
                throw notAssignable(trip);
            }
            trip.assignDriver(driverId, newStartCode(), clock.instant());
            try {
                store.update(trip);
            } catch (ActiveTripConflictException e) {
                throw new ApiException(TripErrorCode.DRIVER_BUSY, "The driver is already on another active trip.");
            }
            log.info("Trip {} assigned to driver {}", tripId, driverId);
            return trip;
        });
    }

    /** Dispatch gave up. Idempotent; refused once a driver is assigned or the trip ended otherwise. */
    public Trip markNoDriverFound(UUID tripId) {
        return withRetries(tripId, trip -> {
            if (trip.status() == TripStatus.NO_DRIVER_FOUND) {
                return trip;
            }
            if (trip.status() != TripStatus.SEARCHING) {
                throw notAssignable(trip);
            }
            trip.noDriverFound(clock.instant());
            store.update(trip);
            return trip;
        });
    }

    /** Safety net for trips stuck in SEARCHING (lost events, dispatch outage). */
    public int closeStuckSearches() {
        Instant cutoff = clock.instant().minus(policy.maxSearchTime());
        List<Trip> stuck = Objects.requireNonNull(tx.execute(status -> trips.findSearchingRequestedBefore(cutoff, 100)));
        int closed = 0;
        for (Trip trip : stuck) {
            try {
                markNoDriverFound(trip.id());
                closed++;
                log.warn("Closed trip {} stuck in SEARCHING since {}", trip.id(), trip.requestedAt());
            } catch (ApiException e) {
                // Changed meanwhile (assigned or cancelled): nothing to do.
            }
        }
        return closed;
    }

    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /** 4 random digits; unguessable within the attempt limit (5 tries of 10,000). */
    static String newStartCode() {
        return String.format("%04d", RANDOM.nextInt(10_000));
    }

    private Trip withRetries(UUID tripId, Function<Trip, Trip> command) {
        for (int attempt = 1; ; attempt++) {
            try {
                return Objects.requireNonNull(tx.execute(status -> command.apply(trips.findById(tripId)
                        .orElseThrow(() -> new ApiException(TripErrorCode.RIDE_NOT_FOUND, "Trip " + tripId + " was not found.")))));
            } catch (ConcurrentTripModificationException e) {
                if (attempt == ATTEMPTS) {
                    throw new ApiException(TripErrorCode.CONCURRENT_MODIFICATION, "The trip changed concurrently. Retry.");
                }
            }
        }
    }

    private static ApiException notAssignable(Trip trip) {
        return new ApiException(TripErrorCode.TRIP_NOT_ASSIGNABLE, "Trip is " + trip.status() + ".",
                Map.of("currentStatus", trip.status().name()));
    }
}
