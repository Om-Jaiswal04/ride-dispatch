package com.ridedispatch.trip.domain;

import static com.ridedispatch.trip.domain.TripFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Drives random command sequences (valid and invalid, by the right and wrong actors) through the aggregate and checks
 * the invariants after every step. Thousands of generated histories cover paths no hand-written test would.
 */
class TripStateMachinePropertiesTest {

    enum Command {
        ASSIGN, ASSIGN_OTHER, ARRIVE, ARRIVE_WRONG_DRIVER, START, START_WRONG_CODE, COMPLETE, RIDER_CANCEL, DRIVER_CANCEL,
        NO_DRIVER_FOUND
    }

    private static final UUID RIDER = UUID.randomUUID();
    private static final UUID DRIVER_A = UUID.randomUUID();
    private static final UUID DRIVER_B = UUID.randomUUID();

    @Property(tries = 2000)
    void invariantsHoldForEveryHistory(@ForAll("histories") List<Command> history) {
        Trip trip = TripFixtures.newTrip(RIDER);
        Instant now = T0;
        TripStatus previous = trip.status();
        UUID lastAssigned = null;

        for (Command command : history) {
            now = now.plusSeconds(5);
            Trip.Snapshot before = trip.snapshot();
            int transitionsBefore = trip.pendingTransitions().size();
            boolean accepted;
            try {
                apply(trip, command, now, lastAssigned);
                accepted = true;
            } catch (InvalidTransitionException | IllegalArgumentException | StartCodeLockedException rejected) {
                accepted = false;
            }

            if (accepted) {
                assertThat(previous.canTransitionTo(trip.status()))
                        .as("%s -> %s via %s must be in the transition table", previous, trip.status(), command).isTrue();
                assertThat(trip.pendingTransitions()).hasSize(transitionsBefore + 1);
                if (command == Command.ASSIGN || command == Command.ASSIGN_OTHER) {
                    lastAssigned = trip.driverId();
                }
            } else {
                Trip.Snapshot after = trip.snapshot();
                if (command == Command.START_WRONG_CODE) {
                    // The one intended side effect of a rejection: a wrong code is counted (at most once, never past the limit).
                    assertThat(after.startCodeFailures() - before.startCodeFailures()).isBetween(0, 1);
                    assertThat(after.startCodeFailures()).isLessThanOrEqualTo(Trip.MAX_START_CODE_FAILURES);
                    assertThat(withFailures(after, before.startCodeFailures())).as("nothing else changes").isEqualTo(before);
                } else {
                    assertThat(after).as("a rejected %s must not change state", command).isEqualTo(before);
                }
                assertThat(trip.pendingTransitions()).hasSize(transitionsBefore);
            }
            if (previous.isTerminal()) {
                assertThat(accepted).as("terminal state %s accepted %s", previous, command).isFalse();
            }
            checkInvariants(trip);
            previous = trip.status();
        }
        checkTransitionChain(trip.pendingTransitions());
    }

    private static void apply(Trip trip, Command command, Instant now, UUID lastAssigned) {
        UUID assigned = trip.driverId() != null ? trip.driverId() : (lastAssigned != null ? lastAssigned : DRIVER_A);
        switch (command) {
            case ASSIGN -> trip.assignDriver(DRIVER_A, "1234", now);
            case ASSIGN_OTHER -> trip.assignDriver(DRIVER_B, "1234", now);
            case ARRIVE -> trip.markDriverArrived(assigned, now);
            case ARRIVE_WRONG_DRIVER -> trip.markDriverArrived(UUID.randomUUID(), now);
            case START -> {
                if (!trip.start(assigned, "1234", now)) {
                    throw new IllegalArgumentException("start refused");
                }
            }
            case START_WRONG_CODE -> {
                trip.start(assigned, "9999", now);   // counted, never starts
                throw new IllegalArgumentException("wrong code");
            }
            case COMPLETE -> trip.complete(assigned, TripFixtures.KORAMANGALA_END, Money.of("200.00", "INR"), now);
            case RIDER_CANCEL -> trip.cancelByRider(RIDER, "reason", null, now);
            case DRIVER_CANCEL -> trip.cancelByDriver(assigned, "reason", now);
            case NO_DRIVER_FOUND -> trip.noDriverFound(now);
        }
    }

    private static Trip.Snapshot withFailures(Trip.Snapshot s, int failures) {
        return new Trip.Snapshot(s.id(), s.riderId(), s.cityId(), s.vehicleType(), s.pickup(), s.dropoff(), s.estimatedFare(),
                s.surgeMultiplier(), s.requestedAt(), s.version(), s.status(), s.driverId(), s.finalFare(), s.assignedAt(),
                s.arrivedAt(), s.startedAt(), s.completedAt(), s.cancelledAt(), s.cancelledBy(), s.cancelReason(),
                s.startCode(), failures, s.cancellationFee(), s.endLocation(), s.quoteId(), s.pickupCell(), s.fareCard(), s.paymentStatus());
    }

    private static void checkInvariants(Trip trip) {
        Trip.Snapshot s = trip.snapshot();
        switch (s.status()) {
            case SEARCHING, NO_DRIVER_FOUND -> assertThat(s.driverId()).isNull();
            case DRIVER_ASSIGNED, DRIVER_ARRIVED, IN_PROGRESS, COMPLETED -> assertThat(s.driverId()).isNotNull();
            case CANCELLED -> assertThat(s.cancelledAt()).isNotNull();
        }
        assertThat(s.finalFare() != null).isEqualTo(s.status() == TripStatus.COMPLETED);
        assertThat(s.cancelledBy() != null).isEqualTo(s.status() == TripStatus.CANCELLED);
        // The aggregate is always restorable from its own snapshot (what persistence relies on).
        assertThat(Trip.restore(s).snapshot()).isEqualTo(s);
    }

    private static void checkTransitionChain(List<TripTransition> transitions) {
        assertThat(transitions.getFirst().from()).isNull();
        for (int i = 1; i < transitions.size(); i++) {
            assertThat(transitions.get(i).from()).isEqualTo(transitions.get(i - 1).to());
            assertThat(transitions.get(i).occurredAt()).isAfterOrEqualTo(transitions.get(i - 1).occurredAt());
        }
    }

    @Provide
    Arbitrary<List<Command>> histories() {
        // Weighted towards the happy path so long, deep histories are common, not just early rejections.
        return Arbitraries.frequencyOf(
                        net.jqwik.api.Tuple.of(5, Arbitraries.just(Command.ASSIGN)),
                        net.jqwik.api.Tuple.of(1, Arbitraries.just(Command.ASSIGN_OTHER)),
                        net.jqwik.api.Tuple.of(4, Arbitraries.just(Command.ARRIVE)),
                        net.jqwik.api.Tuple.of(1, Arbitraries.just(Command.ARRIVE_WRONG_DRIVER)),
                        net.jqwik.api.Tuple.of(4, Arbitraries.just(Command.START)),
                        net.jqwik.api.Tuple.of(1, Arbitraries.just(Command.START_WRONG_CODE)),
                        net.jqwik.api.Tuple.of(3, Arbitraries.just(Command.COMPLETE)),
                        net.jqwik.api.Tuple.of(2, Arbitraries.just(Command.RIDER_CANCEL)),
                        net.jqwik.api.Tuple.of(2, Arbitraries.just(Command.DRIVER_CANCEL)),
                        net.jqwik.api.Tuple.of(1, Arbitraries.just(Command.NO_DRIVER_FOUND)))
                .list().ofMinSize(1).ofMaxSize(15);
    }
}
