package com.ridedispatch.trip.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Ids;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.quote.InvalidQuoteException;
import com.ridedispatch.quote.Quote;
import com.ridedispatch.quote.QuoteCodec;
import com.ridedispatch.trip.domain.City;
import com.ridedispatch.trip.domain.InvalidTransitionException;
import com.ridedispatch.trip.domain.Trip;
import com.ridedispatch.trip.domain.TripStatus;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Rider-facing trip use cases.
 *
 * <p>Transactions are explicit ({@link TransactionTemplate}) rather than annotation-driven because the ride request
 * needs <em>two</em> transactions when it loses a race: PostgreSQL aborts a transaction on a unique violation, so
 * the "what actually happened?" re-read must run in a fresh one.
 */
@Service
public class RideService {

    /** @param quote the signed quote token from pricing-service ({@code POST /api/v1/quotes}) */
    public record RequestRideCommand(UUID riderId, String idempotencyKey, String quote) {

        @Override
        public String toString() {
            return "RequestRideCommand[riderId=" + riderId + ", idempotencyKey=" + idempotencyKey + "]";
        }
    }

    /** @param replayed {@code true} when an earlier request with the same Idempotency-Key created the trip */
    public record RequestRideResult(Trip trip, boolean replayed) {
    }

    /** @param nextBefore cursor for the next (older) page; {@code null} on the last page */
    public record Page(List<Trip> items, @Nullable UUID nextBefore) {
    }

    public static final int MAX_PAGE_SIZE = 100;
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9_\\-:.]{8,64}");
    private static final int CANCEL_ATTEMPTS = 3;
    private static final Logger log = LoggerFactory.getLogger(RideService.class);

    private final TripRepository trips;
    private final TripStore store;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final ServiceAreas serviceAreas;
    private final TripPolicy policy;
    private final QuoteCodec quotes;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnlyTx;

    public RideService(
            TripRepository trips,
            TripStore store,
            IdempotencyKeyRepository idempotencyKeys,
            ServiceAreas serviceAreas,
            TripPolicy policy,
            QuoteCodec quotes,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.trips = trips;
        this.store = store;
        this.idempotencyKeys = idempotencyKeys;
        this.serviceAreas = serviceAreas;
        this.policy = policy;
        this.quotes = quotes;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnlyTx = new TransactionTemplate(transactionManager);
        this.readOnlyTx.setReadOnly(true);
    }

    // ------------------------------------------------------------------ request

    /**
     * Requests a ride exactly once per {@code (rider, Idempotency-Key)}.
     * <ul>
     *   <li>Same key, same body → the original trip is returned ({@code replayed}).</li>
     *   <li>Same key, different body → {@link TripErrorCode#IDEMPOTENCY_KEY_REUSED}.</li>
     *   <li>Rider already has an active trip → {@link TripErrorCode#RIDE_ALREADY_ACTIVE}.</li>
     *   <li>The quote is verified locally — signature, rider, expiry — without calling pricing-service, and creates
     *       at most one trip ({@link TripErrorCode#QUOTE_ALREADY_USED}). A replay of the same request is checked
     *       first, so a retry after the quote expired still returns the original ride.</li>
     * </ul>
     * Correct under concurrency: the unique indexes decide races; the loser re-reads committed state.
     */
    public RequestRideResult requestRide(RequestRideCommand command) {
        if (!IDEMPOTENCY_KEY.matcher(command.idempotencyKey()).matches()) {
            throw new ApiException(TripErrorCode.INVALID_IDEMPOTENCY_KEY,
                    "Idempotency-Key must be 8-64 characters of letters, digits, '-', '_', ':' or '.'.");
        }
        String requestHash = requestHash(command);
        try {
            return Objects.requireNonNull(tx.execute(status -> create(command, requestHash)));
        } catch (ActiveTripConflictException | DuplicateIdempotencyKeyException lostRace) {
            log.debug("Ride request for rider {} lost a race; re-reading committed state", command.riderId());
            return Objects.requireNonNull(tx.execute(status -> resolveAfterRace(command, requestHash)));
        }
    }

    private RequestRideResult create(RequestRideCommand command, String requestHash) {
        Optional<RequestRideResult> replay = replayIfKnown(command, requestHash);
        if (replay.isPresent()) {
            return replay.get();
        }
        Instant now = clock.instant();
        Quote quote = verifiedQuote(command, now);
        // Defence in depth: pricing-service already checked all of this when it priced the ride.
        City city = serviceAreas.city(quote.cityId())
                .filter(c -> c.serves(quote.pickup()) && c.serves(quote.dropoff()))
                .orElseThrow(() -> new ApiException(TripErrorCode.OUTSIDE_SERVICE_AREA,
                        "Pickup and dropoff must both be inside the same service area."));
        if (!quote.estimatedFare().currency().equals(city.currency())) {
            throw invalidQuote();
        }
        if (quote.pickup().distanceMetersTo(quote.dropoff()) < policy.minTripDistanceMeters()) {
            throw new ApiException(TripErrorCode.TRIP_TOO_SHORT,
                    "Pickup and dropoff must be at least " + (long) policy.minTripDistanceMeters() + " m apart.");
        }
        Optional<Trip> active = trips.findActiveByRider(command.riderId());
        if (active.isPresent()) {
            // Under READ COMMITTED a concurrent request with the SAME key may have committed between our key lookup
            // and this query. It commits trip and key atomically, so seeing its trip means its key is visible too.
            return replayIfKnown(command, requestHash).orElseThrow(() -> rideAlreadyActive(active.get().id()));
        }

        Trip trip = Trip.request(Ids.newId(clock), command.riderId(), city.id(), quote.vehicleType(), quote.pickup(),
                quote.dropoff(), quote.estimatedFare(), quote.surgeMultiplier(), quote.quoteId(), quote.pickupCell(),
                quote.fareCard(), now);
        try {
            store.insert(trip);
        } catch (QuoteAlreadyUsedException e) {
            throw new ApiException(TripErrorCode.QUOTE_ALREADY_USED, "This quote was already used. Get a new quote.");
        }
        idempotencyKeys.insert(command.riderId(), command.idempotencyKey(), requestHash, trip.id(), now);
        log.info("Ride {} requested by rider {} in {}", trip.id(), trip.riderId(), city.id());
        return new RequestRideResult(trip, false);
    }

    private RequestRideResult resolveAfterRace(RequestRideCommand command, String requestHash) {
        Optional<RequestRideResult> replay = replayIfKnown(command, requestHash);
        if (replay.isPresent()) {
            return replay.get();                       // same key: the winner created our trip
        }
        Optional<Trip> active = trips.findActiveByRider(command.riderId());
        if (active.isPresent()) {
            throw rideAlreadyActive(active.get().id()); // different key: one active ride per rider
        }
        try {
            return create(command, requestHash);        // the conflicting trip already ended; try once more
        } catch (ActiveTripConflictException | DuplicateIdempotencyKeyException again) {
            throw new ApiException(TripErrorCode.RIDE_ALREADY_ACTIVE, "Another ride request is being processed.");
        }
    }

    private Optional<RequestRideResult> replayIfKnown(RequestRideCommand command, String requestHash) {
        return idempotencyKeys.find(command.riderId(), command.idempotencyKey()).map(stored -> {
            if (!stored.requestHash().equals(requestHash)) {
                throw new ApiException(TripErrorCode.IDEMPOTENCY_KEY_REUSED,
                        "This Idempotency-Key was already used for a different request.");
            }
            Trip trip = trips.findById(stored.tripId())
                    .orElseThrow(() -> new IllegalStateException("idempotency key points to missing trip " + stored.tripId()));
            return new RequestRideResult(trip, true);
        });
    }

    // ------------------------------------------------------------------ queries

    /** Visible to the trip's rider and to its assigned driver; everyone else gets 404 (existence is not leaked). */
    public Trip getRide(UUID callerId, UUID tripId) {
        Trip trip = Objects.requireNonNull(readOnlyTx.execute(status -> trips.findById(tripId)))
                .orElseThrow(() -> rideNotFound(tripId));
        if (!trip.riderId().equals(callerId) && !callerId.equals(trip.driverId())) {
            throw rideNotFound(tripId);
        }
        return trip;
    }

    public Page riderHistory(UUID riderId, @Nullable UUID before, int limit) {
        int size = Math.clamp(limit, 1, MAX_PAGE_SIZE);
        List<Trip> rows = Objects.requireNonNull(readOnlyTx.execute(status -> trips.findByRider(riderId, before, size + 1)));
        if (rows.size() <= size) {
            return new Page(rows, null);
        }
        List<Trip> page = rows.subList(0, size);
        return new Page(List.copyOf(page), page.getLast().id());
    }

    // ------------------------------------------------------------------ cancel

    /**
     * The rider cancels. Idempotent: cancelling an already-cancelled trip returns it unchanged. Retries on optimistic
     * lock conflicts, re-evaluating the rules against the fresh state each time.
     */
    public Trip cancelByRider(UUID riderId, UUID tripId, @Nullable String reason) {
        for (int attempt = 1; ; attempt++) {
            try {
                return Objects.requireNonNull(tx.execute(status -> {
                    Trip trip = trips.findById(tripId).filter(t -> t.riderId().equals(riderId))
                            .orElseThrow(() -> rideNotFound(tripId));
                    if (trip.status() == TripStatus.CANCELLED) {
                        return trip;
                    }
                    try {
                        Instant now = clock.instant();
                        trip.cancelByRider(riderId, reason, cancellationFee(trip, now), now);
                    } catch (InvalidTransitionException e) {
                        throw new ApiException(TripErrorCode.INVALID_STATE_TRANSITION,
                                "A ride in status " + e.current() + " can no longer be cancelled.",
                                Map.of("currentStatus", e.current().name()));
                    }
                    store.update(trip);
                    return trip;
                }));
            } catch (ConcurrentTripModificationException e) {
                if (attempt == CANCEL_ATTEMPTS) {
                    throw new ApiException(TripErrorCode.CONCURRENT_MODIFICATION,
                            "The ride changed while cancelling. Please retry.");
                }
            }
        }
    }

    /**
     * Late-cancellation policy: free while searching and within {@code freeCancellationWindow} after a driver was
     * assigned (they may have just started driving); the city's fee afterwards.
     */
    private @Nullable Money cancellationFee(Trip trip, Instant now) {
        Instant assignedAt = trip.assignedAt();
        if (assignedAt == null || now.isBefore(assignedAt.plus(policy.freeCancellationWindow()))) {
            return null;
        }
        return serviceAreas.city(trip.cityId()).map(City::cancellationFee).filter(fee -> !fee.isZero()).orElse(null);
    }

    // ------------------------------------------------------------------ driver actions

    public Trip markArrived(UUID driverId, UUID tripId) {
        return driverCommand(driverId, tripId, trip -> trip.markDriverArrived(driverId, clock.instant()));
    }

    /**
     * Starts the ride with the rider's code. A wrong code is persisted (attempt counting must survive the error) and
     * then reported as {@link TripErrorCode#INVALID_START_CODE}.
     */
    public Trip start(UUID driverId, UUID tripId, String code) {
        boolean[] accepted = new boolean[1];
        Trip trip = driverCommand(driverId, tripId, t -> {
            try {
                accepted[0] = t.start(driverId, code, clock.instant());
            } catch (com.ridedispatch.trip.domain.StartCodeLockedException e) {
                throw new ApiException(TripErrorCode.START_CODE_LOCKED,
                        "Too many wrong codes. The rider must cancel and request a new ride.");
            }
        });
        if (!accepted[0]) {
            int remaining = Trip.MAX_START_CODE_FAILURES - trip.snapshot().startCodeFailures();
            throw new ApiException(TripErrorCode.INVALID_START_CODE, "The start code is wrong.",
                    Map.of("remainingAttempts", remaining));
        }
        return trip;
    }

    /** Completes the ride; the final fare uses the actual end point (the planned dropoff if none is given). */
    public Trip complete(UUID driverId, UUID tripId, @Nullable GeoPoint end) {
        return driverCommand(driverId, tripId, trip -> {
            GeoPoint actualEnd = end == null ? trip.dropoff() : end;
            trip.complete(driverId, actualEnd, trip.fareTo(actualEnd), clock.instant());
        });
    }

    /** Before arrival: back to searching (re-dispatched). After arrival: cancelled (e.g. rider no-show). */
    public Trip cancelByDriver(UUID driverId, UUID tripId, @Nullable String reason) {
        return driverCommand(driverId, tripId, trip -> trip.cancelByDriver(driverId, reason, clock.instant()));
    }

    /**
     * Runs a driver action on a trip assigned to that driver: not their trip → 404 (no existence leak); wrong status →
     * 409; optimistic-lock conflicts are retried against fresh state.
     */
    private Trip driverCommand(UUID driverId, UUID tripId, java.util.function.Consumer<Trip> action) {
        for (int attempt = 1; ; attempt++) {
            try {
                return Objects.requireNonNull(tx.execute(status -> {
                    Trip trip = trips.findById(tripId).filter(t -> driverId.equals(t.driverId()))
                            .orElseThrow(() -> rideNotFound(tripId));
                    try {
                        action.accept(trip);
                    } catch (InvalidTransitionException e) {
                        throw new ApiException(TripErrorCode.INVALID_STATE_TRANSITION,
                                "Not possible while the ride is " + e.current() + ".",
                                Map.of("currentStatus", e.current().name()));
                    }
                    store.update(trip);
                    return trip;
                }));
            } catch (ConcurrentTripModificationException e) {
                if (attempt == CANCEL_ATTEMPTS) {
                    throw new ApiException(TripErrorCode.CONCURRENT_MODIFICATION, "The ride changed meanwhile. Please retry.");
                }
            }
        }
    }

    // ------------------------------------------------------------------ housekeeping

    public int purgeExpiredIdempotencyKeys() {
        Instant cutoff = clock.instant().minus(policy.idempotencyKeyTtl());
        return Objects.requireNonNull(tx.execute(status -> idempotencyKeys.deleteCreatedBefore(cutoff)));
    }

    // ------------------------------------------------------------------ helpers

    private Quote verifiedQuote(RequestRideCommand command, Instant now) {
        Quote quote;
        try {
            quote = quotes.verify(command.quote());
        } catch (InvalidQuoteException e) {
            log.warn("Rejected ride request from rider {}: {}", command.riderId(), e.reason());
            throw invalidQuote();
        }
        if (!quote.riderId().equals(command.riderId())) {
            log.warn("Rider {} presented quote {} issued to another rider", command.riderId(), quote.quoteId());
            throw invalidQuote();   // same answer as a forgery: reveal nothing about other riders' quotes
        }
        if (quote.isExpiredAt(now)) {
            throw new ApiException(TripErrorCode.QUOTE_EXPIRED, "This quote has expired. Get a new quote.");
        }
        return quote;
    }

    private static ApiException invalidQuote() {
        return new ApiException(TripErrorCode.INVALID_QUOTE, "The quote is not valid. Get a new quote.");
    }

    /** Hash of the request body (the quote token): same key + different quote = a different request. */
    static String requestHash(RequestRideCommand c) {
        String canonical = "v2|" + c.quote();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException rideAlreadyActive(UUID activeTripId) {
        return new ApiException(TripErrorCode.RIDE_ALREADY_ACTIVE, "You already have an active ride.",
                Map.of("activeRideId", activeTripId.toString()));
    }

    private static ApiException rideNotFound(UUID tripId) {
        return new ApiException(TripErrorCode.RIDE_NOT_FOUND, "Ride " + tripId + " was not found.");
    }
}
