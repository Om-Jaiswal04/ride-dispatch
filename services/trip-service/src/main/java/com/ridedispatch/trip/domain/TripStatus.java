package com.ridedispatch.trip.domain;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Trip lifecycle (PLAN.md §7). The allowed transitions are data, not scattered if-statements, so the whole state
 * machine is reviewable in one place and exhaustively testable.
 */
public enum TripStatus {
    SEARCHING,
    DRIVER_ASSIGNED,
    DRIVER_ARRIVED,
    IN_PROGRESS,
    COMPLETED,
    CANCELLED,
    NO_DRIVER_FOUND;

    private static final Map<TripStatus, Set<TripStatus>> ALLOWED = new EnumMap<>(TripStatus.class);

    static {
        ALLOWED.put(SEARCHING, EnumSet.of(DRIVER_ASSIGNED, CANCELLED, NO_DRIVER_FOUND));
        ALLOWED.put(DRIVER_ASSIGNED, EnumSet.of(DRIVER_ARRIVED, CANCELLED, SEARCHING));   // SEARCHING = driver cancelled → re-dispatch
        ALLOWED.put(DRIVER_ARRIVED, EnumSet.of(IN_PROGRESS, CANCELLED));
        ALLOWED.put(IN_PROGRESS, EnumSet.of(COMPLETED));
        ALLOWED.put(COMPLETED, EnumSet.noneOf(TripStatus.class));
        ALLOWED.put(CANCELLED, EnumSet.noneOf(TripStatus.class));
        ALLOWED.put(NO_DRIVER_FOUND, EnumSet.noneOf(TripStatus.class));
        ALLOWED.replaceAll((status, next) -> Collections.unmodifiableSet(next));
    }

    /** Statuses in which the trip still occupies its rider (and, from assignment on, its driver). */
    public static final Set<TripStatus> ACTIVE = Collections.unmodifiableSet(
            EnumSet.of(SEARCHING, DRIVER_ASSIGNED, DRIVER_ARRIVED, IN_PROGRESS));

    /** Statuses in which a driver is attached to the trip and occupied by it. */
    public static final Set<TripStatus> DRIVER_OCCUPIED = Collections.unmodifiableSet(
            EnumSet.of(DRIVER_ASSIGNED, DRIVER_ARRIVED, IN_PROGRESS));

    public boolean canTransitionTo(TripStatus next) {
        return ALLOWED.get(this).contains(next);
    }

    public Set<TripStatus> allowedNext() {
        return ALLOWED.get(this);
    }

    public boolean isTerminal() {
        return ALLOWED.get(this).isEmpty();
    }

    public boolean isActive() {
        return ACTIVE.contains(this);
    }
}
