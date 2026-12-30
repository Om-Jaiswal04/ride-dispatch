package com.ridedispatch.trip.application;

import com.ridedispatch.trip.domain.Trip;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Persistence port for the trip aggregate. Saving a trip also appends its pending transitions to the audit trail. */
public interface TripRepository {

    /**
     * Projects a payment outcome onto the trip, forward only (AUTHORIZED, then CAPTURED / VOIDED / FAILED).
     *
     * @return whether it changed
     */
    boolean recordPaymentStatus(UUID tripId, String status);


    /** @throws ActiveTripConflictException if the rider already has an active trip (unique index) */
    void insert(Trip trip);

    /**
     * Saves changes with optimistic locking.
     *
     * @throws ConcurrentTripModificationException if the stored version is no longer {@code trip.version()}
     * @throws ActiveTripConflictException         if the change would give a driver two active trips
     */
    void update(Trip trip);

    Optional<Trip> findById(UUID id);

    Optional<Trip> findActiveByRider(UUID riderId);

    /** Trips still SEARCHING that were requested before {@code cutoff}, oldest first (reconciler). */
    List<Trip> findSearchingRequestedBefore(java.time.Instant cutoff, int limit);

    /** How many trips are still SEARCHING although requested before {@code cutoff} (an alerting signal). */
    long countSearchingRequestedBefore(java.time.Instant cutoff);

    /** Rider's trips, newest first, strictly older than {@code before} (exclusive) when given. */
    List<Trip> findByRider(UUID riderId, @Nullable UUID before, int limit);
}
