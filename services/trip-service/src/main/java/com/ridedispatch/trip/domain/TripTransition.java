package com.ridedispatch.trip.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One state change, as recorded in the append-only audit trail ({@code trip_transitions}). Phase 3 will also turn
 * these into outbox events.
 *
 * @param from    {@code null} for the creating transition
 * @param actorId the rider/driver who acted, {@code null} for {@link Actor#SYSTEM}
 */
public record TripTransition(
        @Nullable TripStatus from, TripStatus to, Actor actor, @Nullable UUID actorId, @Nullable String reason, Instant occurredAt) {

    public TripTransition {
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
