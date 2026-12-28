package com.ridedispatch.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

class EventEnvelopeTest {

    record SamplePayload(String riderId, double lat, double lng) {
    }

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final SamplePayload PAYLOAD = new SamplePayload("r-1", 12.97, 77.59);

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void createAssignsTimeOrderedIdAndClockTime() {
        EventEnvelope<SamplePayload> env =
                EventEnvelope.create("TripRequested", 1, "trip-1", "trip-service", PAYLOAD, CLOCK);

        assertThat(env.eventId().version()).isEqualTo(7);
        assertThat(env.occurredAt()).isEqualTo(NOW);
        assertThat(env.payload()).isEqualTo(PAYLOAD);
    }

    @Test
    void roundTripsThroughJacksonWithIsoTimestamps() {
        EventEnvelope<SamplePayload> env =
                EventEnvelope.create("TripRequested", 1, "trip-1", "trip-service", PAYLOAD, CLOCK);

        String json = mapper.writeValueAsString(env);
        EventEnvelope<SamplePayload> back = mapper.readValue(json, new TypeReference<>() { });

        assertThat(json).contains("\"occurredAt\":\"2026-12-28T10:00:00Z\"").contains("\"eventType\":\"TripRequested\"");
        assertThat(back).isEqualTo(env);
    }

    @Test
    void deserializationEnforcesInvariants() {
        String invalid = """
                {"eventId":"%s","eventType":"TripRequested","schemaVersion":0,"aggregateId":"trip-1",
                 "occurredAt":"2026-12-28T10:00:00Z","producer":"trip-service","payload":{"riderId":"r","lat":0,"lng":0}}
                """.formatted(UUID.randomUUID());

        assertThatThrownBy(() -> mapper.readValue(invalid, new TypeReference<EventEnvelope<SamplePayload>>() { }))
                .isInstanceOf(DatabindException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasRootCauseMessage("schemaVersion must be >= 1 but was 0");
    }

    @Test
    void rejectsInvalidFields() {
        UUID id = UUID.randomUUID();
        assertThatNullPointerException().isThrownBy(
                () -> new EventEnvelope<>(null, "T", 1, "a", NOW, "p", PAYLOAD));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new EventEnvelope<>(id, " ", 1, "a", NOW, "p", PAYLOAD));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new EventEnvelope<>(id, "T", 0, "a", NOW, "p", PAYLOAD));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new EventEnvelope<>(id, "T", 1, "", NOW, "p", PAYLOAD));
        assertThatNullPointerException().isThrownBy(
                () -> new EventEnvelope<>(id, "T", 1, "a", null, "p", PAYLOAD));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new EventEnvelope<>(id, "T", 1, "a", NOW, "", PAYLOAD));
        assertThatNullPointerException().isThrownBy(
                () -> new EventEnvelope<>(id, "T", 1, "a", NOW, "p", null));
    }
}
