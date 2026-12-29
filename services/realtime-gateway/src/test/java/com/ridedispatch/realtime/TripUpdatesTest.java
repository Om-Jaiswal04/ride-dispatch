package com.ridedispatch.realtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.TripEvents;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TripUpdatesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-28T10:00:00Z"), ZoneOffset.UTC);
    private static final TripEvents.Location PICKUP = new TripEvents.Location(12.9756, 77.6066);

    private final UUID trip = UUID.randomUUID();
    private final UUID rider = UUID.randomUUID();
    private final UUID driver = UUID.randomUUID();

    private Optional<TripUpdates.Push> map(String type, Object payload) {
        JsonNode envelope = JSON.readTree(JSON.writeValueAsString(EventEnvelope.create(type, 1, trip.toString(), "trip-service", payload, CLOCK)));
        return TripUpdates.from(envelope);
    }

    @Test
    void assignmentGoesToRiderAndDriverWithTheNewStatus() {
        TripUpdates.Push push = map(TripEvents.DRIVER_ASSIGNED,
                new TripEvents.TripDriverAssigned(trip, rider, driver, "blr", CLOCK.instant())).orElseThrow();

        assertThat(push.recipients()).containsExactly(rider, driver);
        assertThat(push.message()).containsEntry("type", "TRIP_UPDATE").containsEntry("tripId", trip.toString())
                .containsEntry("event", "TripDriverAssigned").containsEntry("status", "DRIVER_ASSIGNED")
                .containsEntry("driverId", driver.toString()).containsEntry("at", "2026-12-28T10:00:00Z")
                .doesNotContainKey("riderId").doesNotContainKey("cityId");
    }

    @Test
    void everyLifecycleEventMapsToTheStatusItLeavesTheTripIn() {
        Instant at = CLOCK.instant();
        assertThat(status(TripEvents.REQUESTED, new TripEvents.TripRequested(trip, rider, "blr", VehicleType.ECONOMY, PICKUP, PICKUP,
                "150.00", "INR", at, null))).isEqualTo("SEARCHING");
        assertThat(status(TripEvents.DRIVER_ARRIVED, new TripEvents.TripDriverArrived(trip, rider, driver, "blr", at))).isEqualTo("DRIVER_ARRIVED");
        assertThat(status(TripEvents.STARTED, new TripEvents.TripStarted(trip, rider, driver, "blr", at))).isEqualTo("IN_PROGRESS");
        assertThat(status(TripEvents.NO_DRIVER_FOUND, new TripEvents.TripNoDriverFound(trip, rider, "blr", at))).isEqualTo("NO_DRIVER_FOUND");
    }

    private String status(String type, Object payload) {
        return (String) map(type, payload).orElseThrow().message().get("status");
    }

    @Test
    void completionCarriesTheFare() {
        TripUpdates.Push push = map(TripEvents.COMPLETED,
                new TripEvents.TripCompleted(trip, rider, driver, "blr", "182.40", "INR", CLOCK.instant())).orElseThrow();
        assertThat(push.message()).containsEntry("status", "COMPLETED").containsEntry("finalFare", "182.40").containsEntry("currency", "INR");
    }

    @Test
    void aRiderCancellationTellsTheDriverButNotTheFreeTextReason() {
        TripUpdates.Push push = map(TripEvents.CANCELLED, new TripEvents.TripCancelled(trip, rider, driver, "blr", "RIDER",
                "changed my mind, sorry", "DRIVER_ASSIGNED", CLOCK.instant(), "50.00", "INR")).orElseThrow();
        assertThat(push.recipients()).containsExactly(rider, driver);
        assertThat(push.message()).containsEntry("cancelledBy", "RIDER").doesNotContainKey("reason")
                .doesNotContainKey("previousStatus").doesNotContainKey("cancellationFee");
        assertThat(map(TripEvents.CANCELLED, new TripEvents.TripCancelled(trip, rider, null, "blr", "RIDER", null, "SEARCHING",
                CLOCK.instant(), null, null)).orElseThrow().recipients()).as("no driver yet").containsExactly(rider);
    }

    @Test
    void aTripHandedBackToSearchTellsTheRiderAndTheDriverWhoLeft() {
        TripUpdates.Push push = map(TripEvents.RETURNED_TO_SEARCHING, new TripEvents.TripReturnedToSearching(trip, rider, driver,
                "blr", VehicleType.ECONOMY, PICKUP, CLOCK.instant())).orElseThrow();
        assertThat(push.recipients()).containsExactly(rider, driver);
        assertThat(push.message()).containsEntry("status", "SEARCHING").doesNotContainKey("pickup").doesNotContainKey("driverId");
    }

    @Test
    void unknownOrMalformedEventsAreIgnored() {
        assertThat(map("TripTeleported", new TripEvents.TripStarted(trip, rider, driver, "blr", CLOCK.instant()))).isEmpty();
        assertThat(TripUpdates.from(JSON.readTree("{\"eventType\":\"TripStarted\",\"payload\":\"oops\"}"))).isEmpty();
        assertThat(TripUpdates.from(JSON.readTree("{\"eventType\":\"TripStarted\",\"payload\":{\"riderId\":\"not-a-uuid\"}}"))).isEmpty();
    }
}
