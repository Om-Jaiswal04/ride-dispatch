package com.ridedispatch.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.VehicleType;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TripEventsTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-28T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void envelopedEventsRoundTripAndCanBeRoutedByTypeBeforeDecodingThePayload() {
        UUID trip = UUID.randomUUID();
        TripEvents.TripRequested payload = new TripEvents.TripRequested(trip, UUID.randomUUID(), "blr", VehicleType.XL,
                new TripEvents.Location(12.97, 77.6), new TripEvents.Location(12.93, 77.62), "150.00", "INR", clock.instant(),
                "8861892593fffff");
        EventEnvelope<TripEvents.TripRequested> env = EventEnvelope.create(TripEvents.REQUESTED, TripEvents.SCHEMA_VERSION,
                trip.toString(), "trip-service", payload, clock);

        String text = json.writeValueAsString(env);
        JsonNode tree = json.readTree(text);
        assertThat(tree.path("eventType").asString()).isEqualTo("TripRequested");
        EventEnvelope<TripEvents.TripRequested> back = json.readValue(text, new TypeReference<>() { });
        assertThat(back).isEqualTo(env);
        assertThat(back.payload().vehicleType()).isEqualTo(VehicleType.XL);
    }

    @Test
    void nullableFieldsRoundTrip() {
        TripEvents.TripCancelled cancelled = new TripEvents.TripCancelled(UUID.randomUUID(), UUID.randomUUID(), null, "blr",
                "RIDER", null, "SEARCHING", clock.instant(), null, null);
        assertThat(json.readValue(json.writeValueAsString(cancelled), TripEvents.TripCancelled.class)).isEqualTo(cancelled);
    }
}
