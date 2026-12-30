package com.ridedispatch.dispatch.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.observability.StoredTraceContext;
import com.ridedispatch.common.domain.Ids;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.dispatch.application.DispatchSession.Status;
import com.ridedispatch.driverstate.DriverState;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.driverstate.DriverStateRedis.DueOffer;
import com.ridedispatch.driverstate.DriverStateRedis.Nearby;
import com.ridedispatch.driverstate.DriverStateRedis.OfferResult;
import com.ridedispatch.driverstate.DriverStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Matching. For each requested trip a session searches outward in rings, reserves the nearest available driver
 * atomically (driver-state script), offers the trip, and moves on when the offer is declined or expires — until a
 * driver accepts and trip-service confirms the assignment, or the deadline passes.
 *
 * <p>Concurrency: every step on a session runs under that session's lock. Driver-level races (two sessions wanting one
 * driver, accept vs. expiry) are decided atomically inside Redis. Every step ends by rescheduling or unscheduling the
 * session, so no path leaves a session without a next action.
 */
@Service
public class DispatchService {

    /** Outcome of an accept: assigned now, or accepted while trip-service confirmation is still pending. */
    public record AcceptResult(UUID tripId, boolean confirmed) {
    }

    public record CurrentOffer(UUID offerId, UUID tripId, Instant expiresAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final int MAX_CANDIDATES = 200;
    private static final int CONTENTION_ROUNDS = 5;

    private final StoredTraceContext traces;
    private final SessionStore sessions;
    private final DriverStateRedis drivers;
    private final TripCommands trips;
    private final Notifier notifier;
    private final DispatchProperties properties;
    private final Clock clock;

    private final Timer timeToFirstOffer;
    private final Timer timeToAssign;
    private final Counter offersMade;
    private final Counter offersAccepted;
    private final Counter offersDeclined;
    private final Counter offersExpired;
    private final Counter radiusExpansions;
    private final Counter noDriverFound;
    private final Counter assignConflicts;
    private final Counter contentionRetries;
    private final Counter driversReleasedOnCompletion;

    public DispatchService(SessionStore sessions, DriverStateRedis drivers, TripCommands trips, Notifier notifier,
            DispatchProperties properties, Clock clock, MeterRegistry meters, StoredTraceContext traces) {
        this.traces = traces;
        this.sessions = sessions;
        this.drivers = drivers;
        this.trips = trips;
        this.notifier = notifier;
        this.properties = properties;
        this.clock = clock;
        // The 2-second bucket is the SLO boundary (99% of trips get a first offer within 2 s): the burn-rate alerts
        // need it as an exact bucket edge, and generated histogram buckets are not round numbers.
        this.timeToFirstOffer = Timer.builder("dispatch.time.to.first.offer").publishPercentileHistogram()
                .serviceLevelObjectives(Duration.ofSeconds(2))
                .description("Trip requested → first offer sent").register(meters);
        this.timeToAssign = Timer.builder("dispatch.time.to.assign").publishPercentileHistogram()
                .description("Trip requested → driver assigned").register(meters);
        this.offersMade = offers(meters, "made");
        this.offersAccepted = offers(meters, "accepted");
        this.offersDeclined = offers(meters, "declined");
        this.offersExpired = offers(meters, "expired");
        this.radiusExpansions = Counter.builder("dispatch.radius.expansions").register(meters);
        this.noDriverFound = Counter.builder("dispatch.no.driver.found").register(meters);
        this.assignConflicts = Counter.builder("dispatch.assign.conflicts")
                .description("Accepted offers that trip-service refused (trip cancelled or driver busy)").register(meters);
        this.contentionRetries = Counter.builder("dispatch.contention.retries")
                .description("Searches repeated because every candidate was reserved by another session meanwhile").register(meters);
        this.driversReleasedOnCompletion = Counter.builder("dispatch.drivers.released")
                .tag("reason", "trip_completed")
                .description("Drivers returned to service when their trip completed")
                .register(meters);
    }

    private static Counter offers(MeterRegistry meters, String outcome) {
        return Counter.builder("dispatch.offers").tag("outcome", outcome).register(meters);
    }

    // ------------------------------------------------------------------ trip events

    public void onTripRequested(TripEvents.TripRequested e) {
        DispatchSession session = new DispatchSession(e.tripId(), e.cityId(), e.riderId(), e.vehicleType(),
                GeoPoint.of(e.pickup().lat(), e.pickup().lng()), e.requestedAt(),
                e.requestedAt().plus(properties.searchDeadline()), 0, Status.SEARCHING, null, null, 0);
        if (sessions.createIfAbsent(session, Set.of())) {
            sessions.rememberTrace(e.cityId(), e.tripId(), traces.capture());   // the ride's trace, continued by every step
            sessions.scheduleAt(e.cityId(), e.tripId(), clock.instant());
        }
    }

    /** The assigned driver cancelled before arrival: free them and search again without them. */
    public void onReturnedToSearching(TripEvents.TripReturnedToSearching e) {
        Instant now = clock.instant();
        drivers.release(e.cityId(), e.previousDriverId(), e.tripId(), freshCutoff(now));
        sessions.withLock(e.cityId(), e.tripId(), () -> {
            sessions.delete(e.cityId(), e.tripId());
            DispatchSession session = new DispatchSession(e.tripId(), e.cityId(), e.riderId(), e.vehicleType(),
                    GeoPoint.of(e.pickup().lat(), e.pickup().lng()), e.at(), now.plus(properties.searchDeadline()), 0,
                    Status.SEARCHING, null, null, 0);
            sessions.createIfAbsent(session, Set.of(e.previousDriverId()));
            sessions.rememberTrace(e.cityId(), e.tripId(), traces.capture());
            sessions.scheduleAt(e.cityId(), e.tripId(), now);
            return null;
        });
    }

    public void onTripCancelled(TripEvents.TripCancelled e) {
        Instant now = clock.instant();
        sessions.withLock(e.cityId(), e.tripId(), () -> {
            sessions.load(e.cityId(), e.tripId()).ifPresent(s -> {
                if ((s.status() == Status.OFFERED || s.status() == Status.CONFIRMING) && s.driverId() != null) {
                    drivers.release(e.cityId(), s.driverId(), e.tripId(), freshCutoff(now));
                    if (s.offerId() != null) {
                        notifier.offerClosed(s.driverId(), s.offerId(), "TRIP_CANCELLED");
                    }
                }
                sessions.save(s.with(Status.DONE, null, s.driverId()));   // marker: ignore late duplicates
            });
            sessions.unschedule(e.cityId(), e.tripId());
            return null;
        });
        if (e.driverId() != null) {
            drivers.release(e.cityId(), e.driverId(), e.tripId(), freshCutoff(now));   // was ON_TRIP for this trip
        }
    }

    /** trip-service is the source of truth: reflect an assignment (also resolves an earlier ambiguous timeout). */
    public void onDriverAssigned(TripEvents.TripDriverAssigned e) {
        DriverStateRedis.ConfirmResult result = drivers.confirmOnTrip(e.cityId(), e.driverId(), e.tripId(), e.riderId());
        if (result == DriverStateRedis.ConfirmResult.COMMITTED_ELSEWHERE) {
            log.error("Trip {} is assigned to driver {}, who is committed to another trip in live state", e.tripId(), e.driverId());
        }
        sessions.withLock(e.cityId(), e.tripId(), () -> {
            sessions.load(e.cityId(), e.tripId()).filter(s -> s.status() != Status.DONE).ifPresent(s ->
                    sessions.save(s.with(Status.DONE, null, e.driverId())));
            sessions.unschedule(e.cityId(), e.tripId());
            return null;
        });
    }

    /**
     * The ride is over: the driver is available again (or STALE if their last ping is old). Idempotent — the script
     * only releases a driver still ON_TRIP for this trip, so a redelivered event cannot free them from a newer one.
     */
    public void onTripCompleted(TripEvents.TripCompleted e) {
        if (drivers.release(e.cityId(), e.driverId(), e.tripId(), freshCutoff(clock.instant()))) {
            driversReleasedOnCompletion.increment();
        }
    }

    // ------------------------------------------------------------------ scheduled steps

    /** Runs one step of a due session (called by the due-queue poller). */
    public void advance(String city, UUID tripId) {
        traces.continueAs(sessions.trace(city, tripId), "dispatch step", () -> sessions.withLock(city, tripId, () -> {
            step(city, tripId);
            return null;
        }));
    }

    private void step(String city, UUID tripId) {
        Instant now = clock.instant();
        Optional<DispatchSession> loaded = sessions.load(city, tripId);
        if (loaded.isEmpty()) {
            sessions.unschedule(city, tripId);
            return;
        }
        DispatchSession s = loaded.get();
        switch (s.status()) {
            case DONE -> sessions.unschedule(city, tripId);
            case CONFIRMING -> confirmInBackground(s, now);
            case SEARCHING -> search(s, now);
            case OFFERED -> {
                // Safety net behind the offer-expiry poller: resolve an offer whose deadline passed.
                Optional<DriverStateRedis.Offer> offer = drivers.offer(city, s.offerId());
                if (offer.isPresent() && offer.get().state().equals("PENDING") && now.isBefore(offer.get().expiresAt())) {
                    sessions.scheduleAt(city, tripId, offer.get().expiresAt().plusSeconds(1));
                    return;
                }
                if (offer.isPresent() && offer.get().state().equals("ACCEPTED")) {
                    confirmInBackground(s.with(Status.CONFIRMING, null, s.driverId()), now);
                    return;
                }
                if (offer.isPresent() && offer.get().state().equals("PENDING")
                        && drivers.expire(city, new DueOffer(s.offerId(), s.driverId()), now, freshCutoff(now)).isPresent()) {
                    offersExpired.increment();
                    notifier.offerClosed(s.driverId(), s.offerId(), "EXPIRED");
                }
                search(s.with(Status.SEARCHING, null, null), now);
            }
        }
    }

    private void search(DispatchSession s, Instant now) {
        String city = s.cityId();
        if (!now.isBefore(s.deadline())) {
            giveUp(s, now);
            return;
        }
        Set<UUID> tried = sessions.tried(city, s.tripId());
        List<Integer> radii = properties.searchRadiiMeters();
        for (int ring = s.ring(); ring < radii.size(); ring++) {
            if (ring > s.ring()) {
                radiusExpansions.increment();
            }
            // Contention: in a burst many sessions race for the same nearest drivers. If every candidate was taken
            // between our search and our reservation, search again — reserved drivers have left the index, so a fresh
            // query returns the next-nearest free ones. Only a genuinely empty ring moves the search outward.
            for (int round = 0; round < CONTENTION_ROUNDS; round++) {
                int limit = Math.min(MAX_CANDIDATES, properties.candidatesPerRing() + tried.size());
                List<Nearby> candidates = drivers.nearby(city, s.vehicleType(), s.pickup(), radii.get(ring), limit);
                boolean sawUntried = false;
                for (Nearby candidate : candidates) {
                    if (tried.contains(candidate.driverId())) {
                        continue;
                    }
                    sawUntried = true;
                    UUID offerId = Ids.newId(clock);
                    Instant expiresAt = now.plus(properties.offerTimeout());
                    if (drivers.reserve(city, candidate.driverId(), s.tripId(), offerId, expiresAt, freshCutoff(now), now)) {
                        offer(s.withRing(ring), candidate, offerId, expiresAt, now);
                        return;
                    }
                }
                if (!sawUntried) {
                    break;   // nothing untried left in this ring
                }
                contentionRetries.increment();
            }
        }
        // Nobody reservable even in the widest ring: wait for drivers to free up or come online.
        sessions.save(s.withRing(radii.size() - 1).with(Status.SEARCHING, null, null));
        Instant retry = now.plus(properties.emptySearchRetry());
        sessions.scheduleAt(city, s.tripId(), retry.isBefore(s.deadline()) ? retry : s.deadline());
    }

    private void offer(DispatchSession s, Nearby candidate, UUID offerId, Instant expiresAt, Instant now) {
        sessions.addTried(s.cityId(), s.tripId(), candidate.driverId());
        DispatchSession offered = s.offered(offerId, candidate.driverId());
        sessions.save(offered);
        sessions.scheduleAt(s.cityId(), s.tripId(), expiresAt.plusSeconds(1));
        offersMade.increment();
        if (offered.offersMade() == 1) {
            timeToFirstOffer.record(nonNegative(Duration.between(s.requestedAt(), now)));
        }
        notifier.offer(candidate.driverId(), offerId, s.tripId(), s.pickup(), s.vehicleType(), candidate.distanceMeters(), expiresAt);
    }

    private void giveUp(DispatchSession s, Instant now) {
        switch (trips.noDriverFound(s.tripId())) {
            case OK, REJECTED, DRIVER_BUSY -> {
                // REJECTED: the trip moved on meanwhile (cancelled, or assigned by an ambiguous earlier attempt).
                sessions.save(s.with(Status.DONE, null, null));
                sessions.unschedule(s.cityId(), s.tripId());
                noDriverFound.increment();
            }
            case UNAVAILABLE -> sessions.scheduleAt(s.cityId(), s.tripId(), now.plus(properties.confirmRetry()));
        }
    }

    /** Background retry of a confirmation: a refusal is fully handled (state saved) inside {@link #confirm}. */
    private void confirmInBackground(DispatchSession s, Instant now) {
        try {
            confirm(s, now);
        } catch (ApiException refused) {
            log.info("Assignment of trip {} to driver {} refused: {}", s.tripId(), s.driverId(), refused.getMessage());
        }
    }

    /** Asks trip-service to assign the accepting driver; the driver is released if trip-service refuses. */
    private AcceptResult confirm(DispatchSession s, Instant now) {
        UUID driver = java.util.Objects.requireNonNull(s.driverId(), "confirming session has a driver");
        String city = s.cityId();
        return switch (trips.assign(s.tripId(), driver)) {
            case OK -> {
                drivers.confirmOnTrip(city, driver, s.tripId(), s.riderId());
                sessions.save(s.with(Status.DONE, null, driver));
                sessions.unschedule(city, s.tripId());
                offersAccepted.increment();
                timeToAssign.record(nonNegative(Duration.between(s.requestedAt(), now)));
                yield new AcceptResult(s.tripId(), true);
            }
            case REJECTED -> {
                drivers.release(city, driver, s.tripId(), freshCutoff(now));
                sessions.save(s.with(Status.DONE, null, null));
                sessions.unschedule(city, s.tripId());
                assignConflicts.increment();
                throw new ApiException(DispatchErrorCode.TRIP_UNAVAILABLE, "This trip is no longer available.");
            }
            case DRIVER_BUSY -> {
                drivers.release(city, driver, s.tripId(), freshCutoff(now));
                sessions.save(s.with(Status.SEARCHING, null, null));
                sessions.scheduleAt(city, s.tripId(), now);
                assignConflicts.increment();
                throw new ApiException(DispatchErrorCode.TRIP_UNAVAILABLE, "You are already on another trip.");
            }
            case UNAVAILABLE -> {
                // Outcome unknown (trip-service unreachable): keep the driver reserved and retry; the TripDriverAssigned
                // event, if the assignment did happen, also completes this session.
                sessions.save(s.with(Status.CONFIRMING, null, driver));
                sessions.scheduleAt(city, s.tripId(), now.plus(properties.confirmRetry()));
                yield new AcceptResult(s.tripId(), false);
            }
        };
    }

    // ------------------------------------------------------------------ offers

    /** Called by the offer-expiry poller for each offer whose deadline passed. Idempotent across instances. */
    public void onOfferDue(String city, DueOffer due) {
        Instant now = clock.instant();
        Optional<UUID> tripId = drivers.expire(city, due, now, freshCutoff(now));
        if (tripId.isEmpty()) {
            return;
        }
        offersExpired.increment();
        notifier.offerClosed(due.driverId(), due.offerId(), "EXPIRED");
        sessions.withLock(city, tripId.get(), () -> {
            sessions.load(city, tripId.get())
                    .filter(s -> s.status() == Status.OFFERED && due.offerId().equals(s.offerId()))
                    .ifPresent(s -> {
                        sessions.save(s.with(Status.SEARCHING, null, null));
                        sessions.scheduleAt(city, s.tripId(), now);
                    });
            return null;
        });
    }

    public void decline(UUID driverId, UUID offerId) {
        String city = shiftCity(driverId);
        Instant now = clock.instant();
        OfferResult result = drivers.decline(city, driverId, offerId, freshCutoff(now));
        switch (result.outcome()) {
            case OK -> {
                offersDeclined.increment();
                UUID tripId = java.util.Objects.requireNonNull(result.tripId());
                sessions.withLock(city, tripId, () -> {
                    sessions.load(city, tripId)
                            .filter(s -> s.status() == Status.OFFERED && offerId.equals(s.offerId()))
                            .ifPresent(s -> {
                                sessions.save(s.with(Status.SEARCHING, null, null));
                                sessions.scheduleAt(city, tripId, now);
                            });
                    return null;
                });
            }
            case UNKNOWN, NOT_YOURS -> throw offerNotFound();
            case CLOSED, DRIVER_GONE -> throw offerClosed();
        }
    }

    public AcceptResult accept(UUID driverId, UUID offerId) {
        String city = shiftCity(driverId);
        Instant now = clock.instant();
        OfferResult result = drivers.accept(city, driverId, offerId, now);
        return switch (result.outcome()) {
            case UNKNOWN, NOT_YOURS -> throw offerNotFound();
            case CLOSED, DRIVER_GONE -> throw offerClosed();
            case OK -> {
                UUID tripId = java.util.Objects.requireNonNull(result.tripId());
                // The driver's request is its own trace; link it to the ride's so one can be reached from the other.
                yield traces.linkedTo(sessions.trace(city, tripId), "accept offer", () -> sessions.withLock(city, tripId, () -> {
                    Optional<DispatchSession> loaded = sessions.load(city, tripId);
                    if (loaded.isPresent() && loaded.get().status() == Status.DONE) {
                        if (driverId.equals(loaded.get().driverId())) {
                            return new AcceptResult(tripId, true);   // retry of an accept that already succeeded
                        }
                        drivers.release(city, driverId, tripId, freshCutoff(now));   // trip cancelled meanwhile
                        throw new ApiException(DispatchErrorCode.TRIP_UNAVAILABLE, "This trip is no longer available.");
                    }
                    DispatchSession base = loaded.orElseGet(() -> orphanSession(city, tripId, now));
                    DispatchSession confirming = base.with(Status.CONFIRMING, null, driverId);
                    sessions.save(confirming);
                    return confirm(confirming, now);
                }));
            }
        };
    }

    /** The pending offer of a driver, if any (fallback for clients that missed the push). */
    public Optional<CurrentOffer> currentOffer(UUID driverId) {
        Optional<String> city = drivers.shiftCity(driverId);
        if (city.isEmpty()) {
            return Optional.empty();
        }
        Optional<DriverState> state = drivers.state(city.get(), driverId);
        if (state.isEmpty() || state.get().status() != DriverStatus.OFFERED || state.get().offerId() == null) {
            return Optional.empty();
        }
        return drivers.offer(city.get(), state.get().offerId())
                .filter(o -> o.state().equals("PENDING") && clock.instant().isBefore(o.expiresAt()))
                .map(o -> new CurrentOffer(o.offerId(), o.tripId(), o.expiresAt()));
    }

    // ------------------------------------------------------------------ helpers

    /** A session expired from Redis while its offer was still acceptable (rare): enough state to confirm. */
    private DispatchSession orphanSession(String city, UUID tripId, Instant now) {
        return new DispatchSession(tripId, city, new UUID(0, 0), com.ridedispatch.common.domain.VehicleType.ECONOMY,
                GeoPoint.of(0, 0), now, now.plus(properties.searchDeadline()), 0, Status.SEARCHING, null, null, 1);
    }

    private String shiftCity(UUID driverId) {
        return drivers.shiftCity(driverId).orElseThrow(() ->
                new ApiException(DispatchErrorCode.NOT_ON_SHIFT, "You are not online."));
    }

    private Instant freshCutoff(Instant now) {
        return now.minus(properties.driverFreshness());
    }

    private static Duration nonNegative(Duration d) {
        return d.isNegative() ? Duration.ZERO : d;
    }

    private static ApiException offerNotFound() {
        return new ApiException(DispatchErrorCode.OFFER_NOT_FOUND, "No such offer for you.");
    }

    private static ApiException offerClosed() {
        return new ApiException(DispatchErrorCode.OFFER_CLOSED, "This offer is no longer open.");
    }
}
