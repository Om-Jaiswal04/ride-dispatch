package com.ridedispatch.trip.application;

import com.ridedispatch.trip.domain.Trip;
import com.ridedispatch.trip.domain.TripStatus;
import java.time.Clock;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The trip side of the payment saga (choreography, PLAN §9.3). Every payment outcome is projected onto the trip;
 * a failed hold cancels a trip that has not started (dispatch then releases the driver via TripCancelled). Idempotent:
 * redelivered events find the trip already cancelled and the status already recorded.
 */
@Service
public class PaymentOutcomes {

    /** A ride that is already under way is not stopped for a payment problem; it is settled afterwards. */
    private static final Set<TripStatus> CANCELLABLE = EnumSet.of(TripStatus.SEARCHING, TripStatus.DRIVER_ASSIGNED, TripStatus.DRIVER_ARRIVED);
    private static final int ATTEMPTS = 3;
    private static final Logger log = LoggerFactory.getLogger(PaymentOutcomes.class);

    private final TripRepository trips;
    private final TripStore store;
    private final Clock clock;
    private final TransactionTemplate tx;

    public PaymentOutcomes(TripRepository trips, TripStore store, Clock clock, PlatformTransactionManager transactions) {
        this.trips = trips;
        this.store = store;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    public void authorized(UUID tripId) {
        record(tripId, "AUTHORIZED");
    }

    public void captured(UUID tripId) {
        record(tripId, "CAPTURED");
    }

    public void voided(UUID tripId) {
        record(tripId, "VOIDED");
    }

    /** @param stage AUTHORIZE: the hold failed — the ride must not go ahead */
    public void failed(UUID tripId, String stage, String reason) {
        record(tripId, "FAILED");
        if (!"AUTHORIZE".equals(stage)) {
            log.warn("Payment {} failed for trip {} ({}); the trip stands, settlement follows up", stage, tripId, reason);
            return;
        }
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                tx.executeWithoutResult(status -> trips.findById(tripId).ifPresent(trip -> cancelIfNotStarted(trip, reason)));
                return;
            } catch (ConcurrentTripModificationException e) {
                if (attempt == ATTEMPTS) {
                    throw e;   // the consumer retries the event
                }
            }
        }
    }

    private void cancelIfNotStarted(Trip trip, String reason) {
        if (!CANCELLABLE.contains(trip.status())) {
            if (trip.status() == TripStatus.IN_PROGRESS || trip.status() == TripStatus.COMPLETED) {
                log.warn("Payment hold for trip {} failed ({}) after the ride started; it stands", trip.id(), reason);
            }
            return;
        }
        trip.cancelBySystem("payment declined: " + reason, clock.instant());
        store.update(trip);
        log.info("Trip {} cancelled: payment hold failed ({})", trip.id(), reason);
    }

    private void record(UUID tripId, String status) {
        Objects.requireNonNull(tx.execute(s -> trips.recordPaymentStatus(tripId, status)));
    }
}
