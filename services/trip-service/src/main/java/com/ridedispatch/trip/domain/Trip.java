package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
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

    private final UUID id;
    private final UUID riderId;
    private final String cityId;
    private final VehicleType vehicleType;
    private final GeoPoint pickup;
    private final GeoPoint dropoff;
    private final Money estimatedFare;
    private final BigDecimal surgeMultiplier;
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
        checkInvariants();
    }

    /** A rider requests a ride: the trip starts in {@link TripStatus#SEARCHING}. */
    public static Trip request(
            UUID id, UUID riderId, String cityId, VehicleType vehicleType, GeoPoint pickup, GeoPoint dropoff,
            Money estimatedFare, BigDecimal surgeMultiplier, Instant now) {
        Trip trip = new Trip(new Snapshot(id, riderId, cityId, vehicleType, pickup, dropoff, estimatedFare,
                surgeMultiplier, now, 0, TripStatus.SEARCHING, null, null, null, null, null, null, null, null, null));
        trip.pendingTransitions.add(new TripTransition(null, TripStatus.SEARCHING, Actor.RIDER, riderId, null, now));
        return trip;
    }

    /** Rebuilds an aggregate from storage. No transitions are recorded. */
    public static Trip restore(Snapshot snapshot) {
        return new Trip(snapshot);
    }

    // ------------------------------------------------------------------ commands

    public void assignDriver(UUID driver, Instant now) {
        Objects.requireNonNull(driver, "driver");
        transition("assign a driver to", TripStatus.DRIVER_ASSIGNED, Actor.SYSTEM, null, null, now);
        this.driverId = driver;
        this.assignedAt = now;
        checkInvariants();
    }

    public void markDriverArrived(UUID driver, Instant now) {
        requireAssignedDriver(driver, "mark arrival of");
        transition("mark arrival of", TripStatus.DRIVER_ARRIVED, Actor.DRIVER, driver, null, now);
        this.arrivedAt = now;
        checkInvariants();
    }

    public void start(UUID driver, Instant now) {
        requireAssignedDriver(driver, "start");
        transition("start", TripStatus.IN_PROGRESS, Actor.DRIVER, driver, null, now);
        this.startedAt = now;
        checkInvariants();
    }

    public void complete(UUID driver, Money fare, Instant now) {
        requireAssignedDriver(driver, "complete");
        if (!fare.currency().equals(estimatedFare.currency()) || fare.isNegative()) {
            throw new IllegalArgumentException("final fare must be a non-negative amount in " + estimatedFare.currency());
        }
        transition("complete", TripStatus.COMPLETED, Actor.DRIVER, driver, null, now);
        this.finalFare = fare;
        this.completedAt = now;
        checkInvariants();
    }

    /** The rider cancels. Allowed until the ride starts. */
    public void cancelByRider(UUID rider, @Nullable String reason, Instant now) {
        if (!riderId.equals(rider)) {
            throw new IllegalArgumentException("only the trip's rider can cancel it as rider");
        }
        transition("cancel", TripStatus.CANCELLED, Actor.RIDER, rider, reason, now);
        markCancelled(Actor.RIDER, reason, now);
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
            checkInvariants();
        } else {
            transition("cancel", TripStatus.CANCELLED, Actor.DRIVER, driver, reason, now);
            markCancelled(Actor.DRIVER, reason, now);
        }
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
                cancelledAt, cancelledBy, cancelReason);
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
        require(pickup.distanceMetersTo(dropoff) > 0, "pickup and dropoff must differ");
        require(surgeMultiplier.compareTo(BigDecimal.ONE) >= 0, "surge multiplier must be >= 1");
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
            @Nullable Instant cancelledAt, @Nullable Actor cancelledBy, @Nullable String cancelReason) {
    }
}
