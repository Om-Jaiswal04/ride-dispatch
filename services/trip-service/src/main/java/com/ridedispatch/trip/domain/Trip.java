package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The trip aggregate — the single source of truth for a ride's lifecycle.
 *
 * <p>Every command validates the transition against {@link TripStatus}, applies it, and records a
 * {@link TripTransition}. Invariants are checked after every change, so an aggregate can never be observed in an
 * inconsistent state. Concurrency control is optimistic: {@link #version()} is the version the aggregate was
 * loaded at; persistence must reject the save if the stored version moved on.
 *
 * <p>Not thread-safe; an instance lives for one use case invocation.
 */
public final class Trip {

    public static final int MAX_REASON_LENGTH = 200;
    /** Wrong start codes tolerated before starting is blocked (brute-forcing 4 digits would take ~5,000 tries). */
    public static final int MAX_START_CODE_FAILURES = 5;

    private final UUID id;
    private final UUID riderId;
    private final String cityId;
    private final VehicleType vehicleType;
    private final GeoPoint pickup;
    private final GeoPoint dropoff;
    private final Money estimatedFare;
    private final BigDecimal surgeMultiplier;
    private final @Nullable UUID quoteId;
    private final @Nullable String pickupCell;
    private final FareCard fareCard;
    private final @Nullable String paymentStatus;
    private final Instant requestedAt;
    private final long version;

    private TripStatus status;
    private @Nullable UUID driverId;
    private @Nullable Money finalFare;
    private @Nullable Instant assignedAt;
    private @Nullable Instant arrivedAt;
    private @Nullable Instant startedAt;
    private @Nullable Instant completedAt;
    private @Nullable Instant cancelledAt;
    private @Nullable Actor cancelledBy;
    private @Nullable String cancelReason;
    private @Nullable String startCode;
    private int startCodeFailures;
    private @Nullable Money cancellationFee;
    private @Nullable GeoPoint endLocation;

    private final List<TripTransition> pendingTransitions = new ArrayList<>();

    private Trip(Snapshot s) {
        this.id = Objects.requireNonNull(s.id(), "id");
        this.riderId = Objects.requireNonNull(s.riderId(), "riderId");
        this.cityId = Objects.requireNonNull(s.cityId(), "cityId");
        this.vehicleType = Objects.requireNonNull(s.vehicleType(), "vehicleType");
        this.pickup = Objects.requireNonNull(s.pickup(), "pickup");
        this.dropoff = Objects.requireNonNull(s.dropoff(), "dropoff");
        this.estimatedFare = Objects.requireNonNull(s.estimatedFare(), "estimatedFare");
        this.surgeMultiplier = Objects.requireNonNull(s.surgeMultiplier(), "surgeMultiplier");
        this.quoteId = s.quoteId();
        this.pickupCell = s.pickupCell();
        this.fareCard = Objects.requireNonNull(s.fareCard(), "fareCard");
        this.paymentStatus = s.paymentStatus();
        this.requestedAt = Objects.requireNonNull(s.requestedAt(), "requestedAt");
        this.version = s.version();
        this.status = Objects.requireNonNull(s.status(), "status");
        this.driverId = s.driverId();
        this.finalFare = s.finalFare();
        this.assignedAt = s.assignedAt();
        this.arrivedAt = s.arrivedAt();
        this.startedAt = s.startedAt();
        this.completedAt = s.completedAt();
        this.cancelledAt = s.cancelledAt();
        this.cancelledBy = s.cancelledBy();
        this.cancelReason = s.cancelReason();
        this.startCode = s.startCode();
        this.startCodeFailures = s.startCodeFailures();
        this.cancellationFee = s.cancellationFee();
        this.endLocation = s.endLocation();
        checkInvariants();
    }

    /**
     * A rider requests a ride: the trip starts in {@link TripStatus#SEARCHING}.
     *
     * @param fareCard the rates (from the rider's quote) the final fare will be computed with
     */
    public static Trip request(
            UUID id, UUID riderId, String cityId, VehicleType vehicleType, GeoPoint pickup, GeoPoint dropoff,
            Money estimatedFare, BigDecimal surgeMultiplier, UUID quoteId, String pickupCell, FareCard fareCard, Instant now) {
        Trip trip = new Trip(new Snapshot(id, riderId, cityId, vehicleType, pickup, dropoff, estimatedFare,
                surgeMultiplier, now, 0, TripStatus.SEARCHING, null, null, null, null, null, null, null, null, null,
                null, 0, null, null, Objects.requireNonNull(quoteId, "quoteId"), Objects.requireNonNull(pickupCell, "pickupCell"),
                fareCard, null));
        trip.pendingTransitions.add(new TripTransition(null, TripStatus.SEARCHING, Actor.RIDER, riderId, null, now));
        return trip;
    }

    /** Rebuilds an aggregate from storage. No transitions are recorded. */
    public static Trip restore(Snapshot snapshot) {
        return new Trip(snapshot);
    }

    // ------------------------------------------------------------------ commands

    /**
     * @param startCode 4-digit code the rider tells the driver at pickup; generated by the caller (the domain stays
     *                  deterministic and testable)
     */
    public void assignDriver(UUID driver, String startCode, Instant now) {
        Objects.requireNonNull(driver, "driver");
        if (startCode == null || !startCode.matches("[0-9]{4}")) {
            throw new IllegalArgumentException("start code must be 4 digits");
        }
        transition("assign a driver to", TripStatus.DRIVER_ASSIGNED, Actor.SYSTEM, null, null, now);
        this.driverId = driver;
        this.assignedAt = now;
        this.startCode = startCode;
        this.startCodeFailures = 0;
        checkInvariants();
    }

    public void markDriverArrived(UUID driver, Instant now) {
        requireAssignedDriver(driver, "mark arrival of");
        transition("mark arrival of", TripStatus.DRIVER_ARRIVED, Actor.DRIVER, driver, null, now);
        this.arrivedAt = now;
        checkInvariants();
    }

    /**
     * Starts the ride if {@code code} matches the rider's start code. A wrong code is counted and returns {@code false}
     * (the caller must persist that); after {@link #MAX_START_CODE_FAILURES} failures starting is blocked.
     *
     * @throws StartCodeLockedException when too many wrong codes were entered
     */
    public boolean start(UUID driver, String code, Instant now) {
        requireAssignedDriver(driver, "start");
        if (!status.canTransitionTo(TripStatus.IN_PROGRESS)) {
            throw new InvalidTransitionException(status, "start");
        }
        if (startCodeFailures >= MAX_START_CODE_FAILURES) {
            throw new StartCodeLockedException(id);
        }
        // Constant-time comparison: response timing must not reveal how many leading digits were right.
        if (!MessageDigest.isEqual(String.valueOf(code).getBytes(StandardCharsets.UTF_8),
                Objects.requireNonNull(startCode).getBytes(StandardCharsets.UTF_8))) {
            startCodeFailures++;
            return false;
        }
        transition("start", TripStatus.IN_PROGRESS, Actor.DRIVER, driver, null, now);
        this.startedAt = now;
        this.startCode = null;
        checkInvariants();
        return true;
    }

    public void complete(UUID driver, GeoPoint end, Money fare, Instant now) {
        requireAssignedDriver(driver, "complete");
        Objects.requireNonNull(end, "end");
        if (!fare.currency().equals(estimatedFare.currency()) || fare.isNegative()) {
            throw new IllegalArgumentException("final fare must be a non-negative amount in " + estimatedFare.currency());
        }
        transition("complete", TripStatus.COMPLETED, Actor.DRIVER, driver, null, now);
        this.finalFare = fare;
        this.completedAt = now;
        this.endLocation = end;
        checkInvariants();
    }

    /**
     * The rider cancels. Allowed until the ride starts.
     *
     * @param fee cancellation fee decided by policy (late cancellation after a driver was assigned), or {@code null}
     */
    public void cancelByRider(UUID rider, @Nullable String reason, @Nullable Money fee, Instant now) {
        if (!riderId.equals(rider)) {
            throw new IllegalArgumentException("only the trip's rider can cancel it as rider");
        }
        if (fee != null && (assignedAt == null || fee.isNegative() || !fee.currency().equals(estimatedFare.currency()))) {
            throw new IllegalArgumentException("a fee applies only after assignment, as a non-negative trip-currency amount");
        }
        transition("cancel", TripStatus.CANCELLED, Actor.RIDER, rider, reason, now);
        this.cancellationFee = fee;
        markCancelled(Actor.RIDER, reason, now);
    }

    /** When the current driver was assigned, if any (the cancellation-fee policy needs it). */
    public @Nullable Instant assignedAt() {
        return assignedAt;
    }

    /**
     * The assigned driver cancels. Before arrival the trip goes back to {@link TripStatus#SEARCHING} to be
     * re-dispatched (the rider keeps their request); after arrival it is cancelled (e.g. rider no-show).
     */
    public void cancelByDriver(UUID driver, @Nullable String reason, Instant now) {
        requireAssignedDriver(driver, "cancel");
        if (status == TripStatus.DRIVER_ASSIGNED) {
            transition("cancel", TripStatus.SEARCHING, Actor.DRIVER, driver, reason, now);
            this.driverId = null;
            this.assignedAt = null;
            this.startCode = null;
            this.startCodeFailures = 0;
            checkInvariants();
        } else {
            transition("cancel", TripStatus.CANCELLED, Actor.DRIVER, driver, reason, now);
            markCancelled(Actor.DRIVER, reason, now);
        }
    }

    /** The platform cancels (e.g. the payment hold was declined). Allowed until the ride starts. */
    public void cancelBySystem(String reason, Instant now) {
        transition("cancel", TripStatus.CANCELLED, Actor.SYSTEM, null, reason, now);
        markCancelled(Actor.SYSTEM, reason, now);
    }

    /** Dispatch gave up: nobody accepted within the search window. */
    public void noDriverFound(Instant now) {
        transition("give up searching for", TripStatus.NO_DRIVER_FOUND, Actor.SYSTEM, null, null, now);
        checkInvariants();
    }

    /** Transitions applied since load/creation, oldest first, to be persisted with the trip. */
    public List<TripTransition> pendingTransitions() {
        return List.copyOf(pendingTransitions);
    }

    public Snapshot snapshot() {
        return new Snapshot(id, riderId, cityId, vehicleType, pickup, dropoff, estimatedFare, surgeMultiplier,
                requestedAt, version, status, driverId, finalFare, assignedAt, arrivedAt, startedAt, completedAt,
                cancelledAt, cancelledBy, cancelReason, startCode, startCodeFailures, cancellationFee, endLocation,
                quoteId, pickupCell, fareCard, paymentStatus);
    }

    /** The fare for ending the ride at {@code end}: the trip's own rate card and surge, never today's rates. */
    public Money fareTo(GeoPoint end) {
        return fareCard.fare(pickup.distanceMetersTo(end), surgeMultiplier);
    }

    // ------------------------------------------------------------------ internals

    private void transition(String command, TripStatus next, Actor actor, @Nullable UUID actorId,
            @Nullable String reason, Instant now) {
        Objects.requireNonNull(now, "now");
        if (!status.canTransitionTo(next)) {
            throw new InvalidTransitionException(status, command);
        }
        Instant last = lastEventTime();
        if (now.isBefore(last)) {
            throw new IllegalArgumentException("time went backwards: " + now + " is before " + last);
        }
        String normalizedReason = normalizeReason(reason);
        pendingTransitions.add(new TripTransition(status, next, actor, actorId, normalizedReason, now));
        status = next;
    }

    private void markCancelled(Actor by, @Nullable String reason, Instant now) {
        this.startCode = null;
        this.cancelledAt = now;
        this.cancelledBy = by;
        this.cancelReason = normalizeReason(reason);
        checkInvariants();
    }

    private void requireAssignedDriver(UUID driver, String command) {
        if (driverId == null || !driverId.equals(driver)) {
            throw new InvalidTransitionException(status, command + " (not the assigned driver)");
        }
    }

    private Instant lastEventTime() {
        Instant last = requestedAt;
        for (Instant t : new Instant[] {assignedAt, arrivedAt, startedAt, completedAt, cancelledAt}) {
            if (t != null && t.isAfter(last)) {
                last = t;
            }
        }
        if (!pendingTransitions.isEmpty()) {
            Instant pending = pendingTransitions.getLast().occurredAt();
            if (pending.isAfter(last)) {
                last = pending;
            }
        }
        return last;
    }

    private static @Nullable String normalizeReason(@Nullable String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String stripped = reason.strip();
        if (stripped.length() > MAX_REASON_LENGTH) {
            throw new IllegalArgumentException("reason must be at most " + MAX_REASON_LENGTH + " characters");
        }
        return stripped;
    }

    private void checkInvariants() {
        boolean needsDriver = TripStatus.DRIVER_OCCUPIED.contains(status) || status == TripStatus.COMPLETED;
        boolean forbidsDriver = status == TripStatus.SEARCHING || status == TripStatus.NO_DRIVER_FOUND;
        require(!needsDriver || driverId != null, "status " + status + " requires a driver");
        require(!forbidsDriver || driverId == null, "status " + status + " must not have a driver");
        require(!needsDriver || assignedAt != null, "an assigned trip must have assignedAt");
        require((status == TripStatus.COMPLETED) == (finalFare != null && completedAt != null),
                "finalFare/completedAt are set exactly when COMPLETED");
        require((status == TripStatus.CANCELLED) == (cancelledAt != null && cancelledBy != null),
                "cancelledAt/cancelledBy are set exactly when CANCELLED");
        require(status != TripStatus.IN_PROGRESS && status != TripStatus.COMPLETED || startedAt != null,
                "a started trip must have startedAt");
        boolean awaitingStart = status == TripStatus.DRIVER_ASSIGNED || status == TripStatus.DRIVER_ARRIVED;
        require(awaitingStart == (startCode != null), "a start code exists exactly while waiting to start");
        require(startCodeFailures >= 0 && startCodeFailures <= MAX_START_CODE_FAILURES, "start code failures in range");
        require(cancellationFee == null || cancelledBy == Actor.RIDER, "only a rider's cancellation carries a fee");
        require((status == TripStatus.COMPLETED) == (endLocation != null), "end location set exactly when COMPLETED");
        require(pickup.distanceMetersTo(dropoff) > 0, "pickup and dropoff must differ");
        require(surgeMultiplier.compareTo(BigDecimal.ONE) >= 0, "surge multiplier must be >= 1");
        require(fareCard.currency().equals(estimatedFare.currency()), "rate card and fare share the trip currency");
        require(version >= 0, "version must not be negative");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("trip invariant violated: " + message);
        }
    }

    // ------------------------------------------------------------------ accessors

    public UUID id() { return id; }
    public UUID riderId() { return riderId; }
    public String cityId() { return cityId; }
    public VehicleType vehicleType() { return vehicleType; }
    public GeoPoint pickup() { return pickup; }
    public GeoPoint dropoff() { return dropoff; }
    public Money estimatedFare() { return estimatedFare; }
    public BigDecimal surgeMultiplier() { return surgeMultiplier; }
    /** {@code null} only for trips created before quotes existed (Phase 1–4 data). */
    public @Nullable UUID quoteId() { return quoteId; }
    public @Nullable String pickupCell() { return pickupCell; }
    public FareCard fareCard() { return fareCard; }
    /** Latest payment outcome reported by payment-service (a projection; not part of the trip's own state machine). */
    public @Nullable String paymentStatus() { return paymentStatus; }
    public Instant requestedAt() { return requestedAt; }
    public long version() { return version; }
    public TripStatus status() { return status; }
    public @Nullable UUID driverId() { return driverId; }

    /** Full persistent state; also the input to {@link #restore}. */
    public record Snapshot(
            UUID id, UUID riderId, String cityId, VehicleType vehicleType, GeoPoint pickup, GeoPoint dropoff,
            Money estimatedFare, BigDecimal surgeMultiplier, Instant requestedAt, long version, TripStatus status,
            @Nullable UUID driverId, @Nullable Money finalFare, @Nullable Instant assignedAt,
            @Nullable Instant arrivedAt, @Nullable Instant startedAt, @Nullable Instant completedAt,
            @Nullable Instant cancelledAt, @Nullable Actor cancelledBy, @Nullable String cancelReason,
            @Nullable String startCode, int startCodeFailures, @Nullable Money cancellationFee, @Nullable GeoPoint endLocation,
            @Nullable UUID quoteId, @Nullable String pickupCell, FareCard fareCard, @Nullable String paymentStatus) {

        /** Never print the start code. */
        @Override
        public String toString() {
            return "Trip.Snapshot[id=" + id + ", status=" + status + ", version=" + version + "]";
        }
    }
}
