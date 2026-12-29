package com.ridedispatch.dispatch.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Port: dispatch sessions, their due queue and per-session locks (Redis). */
public interface SessionStore {

    /** Stores the trace the session belongs to (W3C traceparent), so later steps continue it. */
    void rememberTrace(String city, UUID tripId, @org.jspecify.annotations.Nullable String traceparent);

    /** The trace stored with the session, if any. */
    @org.jspecify.annotations.Nullable String trace(String city, UUID tripId);

    /** Creates the session unless one exists (duplicate events); returns whether it was created. */
    boolean createIfAbsent(DispatchSession session, Set<UUID> excludedDrivers);

    Optional<DispatchSession> load(String city, UUID tripId);

    void save(DispatchSession session);

    /** Removes a finished session's state; returns whether it existed. */
    boolean delete(String city, UUID tripId);

    Set<UUID> tried(String city, UUID tripId);

    void addTried(String city, UUID tripId, UUID driverId);

    /** Schedules (or reschedules) the session's next step. */
    void scheduleAt(String city, UUID tripId, Instant at);

    void unschedule(String city, UUID tripId);

    /**
     * Claims up to {@code limit} sessions due at {@code now}. Claimed entries are not removed but pushed {@code lease}
     * into the future: if this instance dies before finishing, another instance picks them up after the lease.
     */
    List<UUID> claimDue(String city, Instant now, Duration lease, int limit);

    /** Runs {@code action} holding the session's lock; waits briefly if another step holds it. */
    <T> T withLock(String city, UUID tripId, Supplier<T> action);
}
