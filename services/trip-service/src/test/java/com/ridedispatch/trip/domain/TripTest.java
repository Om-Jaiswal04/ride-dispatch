package com.ridedispatch.trip.domain;

import static com.ridedispatch.trip.domain.TripFixtures.CELL;
import static com.ridedispatch.trip.domain.TripFixtures.ECONOMY;
import static com.ridedispatch.trip.domain.TripFixtures.KORAMANGALA;
import static com.ridedispatch.trip.domain.TripFixtures.KORAMANGALA_END;
import static com.ridedispatch.trip.domain.TripFixtures.MG_ROAD;
import static com.ridedispatch.trip.domain.TripFixtures.T0;
import static com.ridedispatch.trip.domain.TripFixtures.newTrip;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TripTest {

    private final UUID rider = UUID.randomUUID();
    private final UUID driver = UUID.randomUUID();

    @Test
    void requestStartsSearchingAndRecordsTheCreation() {
        Trip trip = newTrip(rider);

        assertThat(trip.status()).isEqualTo(TripStatus.SEARCHING);
        assertThat(trip.driverId()).isNull();
        assertThat(trip.version()).isZero();
        assertThat(trip.pendingTransitions()).singleElement().satisfies(t -> {
            assertThat(t.from()).isNull();
            assertThat(t.to()).isEqualTo(TripStatus.SEARCHING);
            assertThat(t.actor()).isEqualTo(Actor.RIDER);
            assertThat(t.actorId()).isEqualTo(rider);
        });
    }

    @Test
    void happyPathThroughEveryStage() {
        Trip trip = newTrip(rider);
        trip.assignDriver(driver, "1234", T0.plusSeconds(10));
        trip.markDriverArrived(driver, T0.plusSeconds(300));
        trip.start(driver, "1234", T0.plusSeconds(360));
        trip.complete(driver, TripFixtures.KORAMANGALA_END, Money.of("162.50", "INR"), T0.plusSeconds(1500));

        Trip.Snapshot s = trip.snapshot();
        assertThat(s.status()).isEqualTo(TripStatus.COMPLETED);
        assertThat(s.driverId()).isEqualTo(driver);
        assertThat(s.finalFare()).isEqualTo(Money.of("162.50", "INR"));
        assertThat(trip.pendingTransitions()).extracting(TripTransition::to).containsExactly(
                TripStatus.SEARCHING, TripStatus.DRIVER_ASSIGNED, TripStatus.DRIVER_ARRIVED,
                TripStatus.IN_PROGRESS, TripStatus.COMPLETED);
    }

    @Test
    void riderCanCancelUntilTheRideStarts() {
        for (int stage = 0; stage < 3; stage++) {
            Trip trip = newTrip(rider);
            if (stage >= 1) {
                trip.assignDriver(driver, "1234", T0.plusSeconds(1));
            }
            if (stage >= 2) {
                trip.markDriverArrived(driver, T0.plusSeconds(2));
            }
            trip.cancelByRider(rider, "  changed my mind  ", null, T0.plusSeconds(3));
            assertThat(trip.snapshot().cancelledBy()).isEqualTo(Actor.RIDER);
            assertThat(trip.snapshot().cancelReason()).isEqualTo("changed my mind");
        }
        Trip started = newTrip(rider);
        started.assignDriver(driver, "1234", T0.plusSeconds(1));
        started.markDriverArrived(driver, T0.plusSeconds(2));
        started.start(driver, "1234", T0.plusSeconds(3));
        assertThatThrownBy(() -> started.cancelByRider(rider, null, null, T0.plusSeconds(4)))
                .isInstanceOf(InvalidTransitionException.class).hasMessageContaining("IN_PROGRESS");
    }

    @Test
    void driverCancellingBeforeArrivalSendsTheTripBackToSearching() {
        Trip trip = newTrip(rider);
        trip.assignDriver(driver, "1234", T0.plusSeconds(1));

        trip.cancelByDriver(driver, "flat tyre", T0.plusSeconds(2));

        assertThat(trip.status()).isEqualTo(TripStatus.SEARCHING);
        assertThat(trip.driverId()).isNull();
        assertThat(trip.snapshot().assignedAt()).isNull();
        assertThat(trip.pendingTransitions().getLast()).satisfies(t -> {
            assertThat(t.actor()).isEqualTo(Actor.DRIVER);
            assertThat(t.reason()).isEqualTo("flat tyre");
        });
        UUID secondDriver = UUID.randomUUID();
        trip.assignDriver(secondDriver, "1234", T0.plusSeconds(3));
        assertThat(trip.driverId()).isEqualTo(secondDriver);
    }

    @Test
    void driverCancellingAfterArrivalCancelsTheTrip() {
        Trip trip = newTrip(rider);
        trip.assignDriver(driver, "1234", T0.plusSeconds(1));
        trip.markDriverArrived(driver, T0.plusSeconds(2));

        trip.cancelByDriver(driver, "rider no-show", T0.plusSeconds(600));

        assertThat(trip.status()).isEqualTo(TripStatus.CANCELLED);
        assertThat(trip.snapshot().cancelledBy()).isEqualTo(Actor.DRIVER);
        assertThat(trip.driverId()).as("kept for the record").isEqualTo(driver);
    }

    @Test
    void onlyTheAssignedDriverCanActOnTheTrip() {
        Trip trip = newTrip(rider);
        trip.assignDriver(driver, "1234", T0.plusSeconds(1));
        UUID stranger = UUID.randomUUID();
        assertThatThrownBy(() -> trip.markDriverArrived(stranger, T0.plusSeconds(2))).isInstanceOf(InvalidTransitionException.class);
        assertThatThrownBy(() -> trip.cancelByDriver(stranger, null, T0.plusSeconds(2))).isInstanceOf(InvalidTransitionException.class);
        assertThatIllegalArgumentException().isThrownBy(() -> trip.cancelByRider(stranger, null, null, T0.plusSeconds(2)));
    }

    @Test
    void terminalTripsRejectEveryCommand() {
        Trip trip = newTrip(rider);
        trip.noDriverFound(T0.plusSeconds(120));
        assertThatThrownBy(() -> trip.assignDriver(driver, "1234", T0.plusSeconds(121))).isInstanceOf(InvalidTransitionException.class);
        assertThatThrownBy(() -> trip.cancelByRider(rider, null, null, T0.plusSeconds(121))).isInstanceOf(InvalidTransitionException.class);
        assertThat(trip.status()).isEqualTo(TripStatus.NO_DRIVER_FOUND);
    }

    @Test
    void timeCannotGoBackwards() {
        Trip trip = newTrip(rider);
        assertThatIllegalArgumentException().isThrownBy(() -> trip.assignDriver(driver, "1234", T0.minusSeconds(1)))
                .withMessageContaining("backwards");
        assertThat(trip.status()).as("a rejected command changes nothing").isEqualTo(TripStatus.SEARCHING);
    }

    @Test
    void finalFareMustBeInTheTripCurrency() {
        Trip trip = newTrip(rider);
        trip.assignDriver(driver, "1234", T0.plusSeconds(1));
        trip.markDriverArrived(driver, T0.plusSeconds(2));
        trip.start(driver, "1234", T0.plusSeconds(3));
        assertThatIllegalArgumentException().isThrownBy(() -> trip.complete(driver, TripFixtures.KORAMANGALA_END, Money.of("10", "USD"), T0.plusSeconds(4)));
    }

    @Test
    void overlongCancelReasonIsRejected() {
        Trip trip = newTrip(rider);
        assertThatIllegalArgumentException().isThrownBy(() -> trip.cancelByRider(rider, "x".repeat(201), null, T0.plusSeconds(1)));
    }

    @Test
    void wrongStartCodesAreCountedAndEventuallyLockTheStart() {
        Trip trip = newTrip(rider);
        trip.assignDriver(driver, "4821", T0.plusSeconds(1));
        trip.markDriverArrived(driver, T0.plusSeconds(2));

        for (int i = 1; i < Trip.MAX_START_CODE_FAILURES; i++) {
            assertThat(trip.start(driver, "0000", T0.plusSeconds(3))).isFalse();
            assertThat(trip.snapshot().startCodeFailures()).isEqualTo(i);
        }
        assertThat(trip.start(driver, "4821", T0.plusSeconds(4))).as("right code before the limit").isTrue();
        assertThat(trip.status()).isEqualTo(TripStatus.IN_PROGRESS);
        assertThat(trip.snapshot().startCode()).as("cleared once used").isNull();

        Trip locked = newTrip(rider);
        locked.assignDriver(driver, "4821", T0.plusSeconds(1));
        locked.markDriverArrived(driver, T0.plusSeconds(2));
        for (int i = 0; i < Trip.MAX_START_CODE_FAILURES; i++) {
            locked.start(driver, "0000", T0.plusSeconds(3));
        }
        assertThatThrownBy(() -> locked.start(driver, "4821", T0.plusSeconds(4))).isInstanceOf(StartCodeLockedException.class);
        assertThat(locked.status()).isEqualTo(TripStatus.DRIVER_ARRIVED);
    }

    @Test
    void theStartCodeExistsOnlyWhileWaitingForPickup() {
        Trip trip = newTrip(rider);
        assertThatIllegalArgumentException().isThrownBy(() -> trip.assignDriver(driver, "12a4", T0.plusSeconds(1)));
        trip.assignDriver(driver, "1234", T0.plusSeconds(1));
        assertThat(trip.snapshot().startCode()).isEqualTo("1234");
        assertThat(trip.snapshot().toString()).doesNotContain("1234");

        trip.cancelByDriver(driver, "car trouble", T0.plusSeconds(2));
        assertThat(trip.snapshot().startCode()).as("re-dispatch invalidates the old code").isNull();
        assertThatThrownBy(() -> trip.start(driver, "1234", T0.plusSeconds(3))).isInstanceOf(InvalidTransitionException.class);
    }

    @Test
    void aCancellationFeeOnlyAppliesToARiderCancellingAfterAssignment() {
        Trip searching = newTrip(rider);
        assertThatIllegalArgumentException().isThrownBy(() ->
                searching.cancelByRider(rider, null, Money.of("50", "INR"), T0.plusSeconds(1)));

        Trip assigned = newTrip(rider);
        assigned.assignDriver(driver, "1234", T0.plusSeconds(1));
        assertThatIllegalArgumentException().isThrownBy(() -> assigned.cancelByRider(rider, null, Money.of("5", "USD"), T0.plusSeconds(200)));
        assigned.cancelByRider(rider, null, Money.of("50", "INR"), T0.plusSeconds(200));
        assertThat(assigned.snapshot().cancellationFee()).isEqualTo(Money.of("50.00", "INR"));
    }

    @Test
    void completionRecordsWhereTheRideEnded() {
        Trip trip = newTrip(rider);
        trip.assignDriver(driver, "1234", T0.plusSeconds(1));
        trip.markDriverArrived(driver, T0.plusSeconds(2));
        trip.start(driver, "1234", T0.plusSeconds(3));
        trip.complete(driver, KORAMANGALA, Money.of("120", "INR"), T0.plusSeconds(900));
        assertThat(trip.snapshot().endLocation()).isEqualTo(KORAMANGALA);
    }

    @Test
    void theFinalFareUsesTheTripsOwnRateCardAndSurge() {
        Trip surging = newTrip(rider, new BigDecimal("1.50"));
        assertThat(surging.fareTo(KORAMANGALA_END)).isEqualTo(ECONOMY.fare(MG_ROAD.distanceMetersTo(KORAMANGALA_END), new BigDecimal("1.50")));
        assertThat(surging.fareTo(KORAMANGALA_END).amount()).isGreaterThan(newTrip(rider).fareTo(KORAMANGALA_END).amount());
        assertThat(surging.quoteId()).isNotNull();
        assertThat(surging.pickupCell()).isEqualTo(CELL);
    }

    @Test
    void thePlatformCanCancelUntilTheRideStarts() {
        Trip searching = newTrip(rider);
        searching.cancelBySystem("payment declined: insufficient_funds", T0.plusSeconds(1));
        assertThat(searching.status()).isEqualTo(TripStatus.CANCELLED);
        assertThat(searching.snapshot().cancelledBy()).isEqualTo(Actor.SYSTEM);
        assertThat(searching.snapshot().cancellationFee()).as("never a fee for the platform's cancellation").isNull();

        Trip arrived = newTrip(rider);
        arrived.assignDriver(driver, "1234", T0.plusSeconds(1));
        arrived.markDriverArrived(driver, T0.plusSeconds(2));
        arrived.cancelBySystem("payment declined", T0.plusSeconds(3));
        assertThat(arrived.snapshot().startCode()).isNull();

        Trip riding = newTrip(rider);
        riding.assignDriver(driver, "1234", T0.plusSeconds(1));
        riding.markDriverArrived(driver, T0.plusSeconds(2));
        riding.start(driver, "1234", T0.plusSeconds(3));
        assertThatThrownBy(() -> riding.cancelBySystem("too late", T0.plusSeconds(4))).isInstanceOf(InvalidTransitionException.class);
    }

    @Test
    void restoringAnInconsistentSnapshotFailsFast() {
        Trip.Snapshot assignedWithoutDriver = new Trip.Snapshot(UUID.randomUUID(), rider, "blr", VehicleType.ECONOMY,
                MG_ROAD, KORAMANGALA, Money.of("150", "INR"), new BigDecimal("1.00"), T0, 3, TripStatus.DRIVER_ASSIGNED,
                null, null, T0, null, null, null, null, null, null, null, 0, null, null, UUID.randomUUID(), CELL, ECONOMY, null);
        assertThatIllegalStateException().isThrownBy(() -> Trip.restore(assignedWithoutDriver))
                .withMessageContaining("requires a driver");
    }

    @Test
    void restoreRecordsNoTransitionsAndKeepsTheVersion() {
        Trip original = newTrip(rider);
        Trip.Snapshot stored = original.snapshot();
        Trip.Snapshot atVersion7 = new Trip.Snapshot(stored.id(), stored.riderId(), stored.cityId(), stored.vehicleType(),
                stored.pickup(), stored.dropoff(), stored.estimatedFare(), stored.surgeMultiplier(), stored.requestedAt(),
                7, stored.status(), null, null, null, null, null, null, null, null, null, null, 0, null, null, stored.quoteId(),
                stored.pickupCell(), stored.fareCard(), null);
        Trip restored = Trip.restore(atVersion7);
        assertThat(restored.pendingTransitions()).isEmpty();
        assertThat(restored.version()).isEqualTo(7);
    }
}
