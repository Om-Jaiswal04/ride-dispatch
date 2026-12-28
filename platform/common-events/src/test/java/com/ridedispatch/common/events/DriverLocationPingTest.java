package com.ridedispatch.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DriverLocationPingTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void roundTripsThroughJson() {
        DriverLocationPing ping = new DriverLocationPing(1, UUID.randomUUID(), 12.97, 77.59, 90.0, 8.5, NOW.minusMillis(40), NOW);
        assertThat(json.readValue(json.writeValueAsString(ping), DriverLocationPing.class)).isEqualTo(ping);
    }

    @Test
    void optionalFieldsMayBeAbsent() {
        String minimal = "{\"v\":1,\"driverId\":\"%s\",\"lat\":12.9,\"lng\":77.6,\"receivedAt\":\"2026-12-28T10:00:00Z\"}"
                .formatted(UUID.randomUUID());
        DriverLocationPing ping = json.readValue(minimal, DriverLocationPing.class);
        assertThat(ping.heading()).isNull();
        assertThat(ping.deviceTime()).isNull();
    }

    @Test
    void rejectsImpossibleValues() {
        UUID id = UUID.randomUUID();
        assertThatIllegalArgumentException().isThrownBy(() -> new DriverLocationPing(1, id, 91, 0, null, null, null, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new DriverLocationPing(1, id, 0, 0, 360.0, null, null, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new DriverLocationPing(1, id, 0, 0, null, -1.0, null, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new DriverLocationPing(0, id, 0, 0, null, null, null, NOW));
    }
}
