package com.ridedispatch.trip.domain;

import static com.ridedispatch.trip.domain.TripStatus.CANCELLED;
import static com.ridedispatch.trip.domain.TripStatus.COMPLETED;
import static com.ridedispatch.trip.domain.TripStatus.DRIVER_ARRIVED;
import static com.ridedispatch.trip.domain.TripStatus.DRIVER_ASSIGNED;
import static com.ridedispatch.trip.domain.TripStatus.IN_PROGRESS;
import static com.ridedispatch.trip.domain.TripStatus.NO_DRIVER_FOUND;
import static com.ridedispatch.trip.domain.TripStatus.SEARCHING;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TripStatusTest {

    /** The complete specification (PLAN.md §7). Every one of the 49 pairs is checked against it. */
    private static final Map<TripStatus, Set<TripStatus>> SPEC = Map.of(
            SEARCHING, EnumSet.of(DRIVER_ASSIGNED, CANCELLED, NO_DRIVER_FOUND),
            DRIVER_ASSIGNED, EnumSet.of(DRIVER_ARRIVED, CANCELLED, SEARCHING),
            DRIVER_ARRIVED, EnumSet.of(IN_PROGRESS, CANCELLED),
            IN_PROGRESS, EnumSet.of(COMPLETED),
            COMPLETED, EnumSet.noneOf(TripStatus.class),
            CANCELLED, EnumSet.noneOf(TripStatus.class),
            NO_DRIVER_FOUND, EnumSet.noneOf(TripStatus.class));

    @Test
    void transitionTableMatchesTheSpecificationExhaustively() {
        for (TripStatus from : TripStatus.values()) {
            for (TripStatus to : TripStatus.values()) {
                assertThat(from.canTransitionTo(to)).as("%s -> %s", from, to).isEqualTo(SPEC.get(from).contains(to));
            }
        }
    }

    @Test
    void terminalAndActiveSetsAreConsistent() {
        assertThat(EnumSet.allOf(TripStatus.class).stream().filter(TripStatus::isTerminal))
                .containsExactlyInAnyOrder(COMPLETED, CANCELLED, NO_DRIVER_FOUND);
        assertThat(TripStatus.ACTIVE).containsExactlyInAnyOrder(SEARCHING, DRIVER_ASSIGNED, DRIVER_ARRIVED, IN_PROGRESS);
        for (TripStatus s : TripStatus.values()) {
            assertThat(s.isActive()).as("active xor terminal for %s", s).isNotEqualTo(s.isTerminal());
        }
        assertThat(TripStatus.ACTIVE).containsAll(TripStatus.DRIVER_OCCUPIED);
    }

    @Test
    void noStatusTransitionsToItself() {
        for (TripStatus s : TripStatus.values()) {
            assertThat(s.canTransitionTo(s)).as(s.name()).isFalse();
        }
    }
}
