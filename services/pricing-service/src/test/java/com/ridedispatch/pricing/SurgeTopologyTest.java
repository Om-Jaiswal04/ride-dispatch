package com.ridedispatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.pricing.adapter.in.streams.SurgeTopology;
import com.ridedispatch.pricing.application.Cells;
import com.ridedispatch.pricing.application.SurgeSettings;
import com.uber.h3core.H3Core;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The surge topology end to end in memory, with a controlled wall clock (Kafka's TopologyTestDriver). */
class SurgeTopologyTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant T0 = Instant.parse("2026-12-28T18:00:05Z");
    private static final GeoPoint HOTSPOT = GeoPoint.of(12.9716, 77.5946);
    private static final SurgeSettings SETTINGS = new SurgeSettings(true, Duration.ofMinutes(5), Duration.ofSeconds(15), 0.5, 1.0,
            3, 0.5, 0.5, Duration.ofSeconds(90), Duration.ofSeconds(15), Duration.ofMinutes(3), 3);

    private static H3Core h3;
    private static Cells cells;

    @TempDir
    Path stateDir;

    private TopologyTestDriver driver;
    private TestInputTopic<String, String> tripEvents;
    private TestInputTopic<String, String> supply;
    private TestOutputTopic<String, String> surge;
    private String hotspot;

    @BeforeEach
    void setUp() throws IOException {
        if (h3 == null) {
            h3 = H3Core.newInstance();
            cells = new Cells() {
                @Override
                public String cellOf(GeoPoint p) {
                    return h3.latLngToCellAddress(p.lat(), p.lng(), RESOLUTION);
                }

                @Override
                public List<String> disk(String cell) {
                    return h3.gridDisk(cell, 1);
                }
            };
        }
        StreamsBuilder builder = new StreamsBuilder();
        SurgeTopology.define(builder, SETTINGS, SETTINGS.model(new BigDecimal("3.00")), cells);
        Properties props = new Properties();
        props.put(StreamsConfig.APPLICATION_ID_CONFIG, "surge-test");
        props.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "unused:9092");
        props.put(StreamsConfig.STATE_DIR_CONFIG, stateDir.toString());
        driver = new TopologyTestDriver(builder.build(), props, T0);
        tripEvents = driver.createInputTopic(Topics.TRIP_EVENTS, new StringSerializer(), new StringSerializer());
        supply = driver.createInputTopic(Topics.SURGE_SUPPLY, new StringSerializer(), new StringSerializer());
        surge = driver.createOutputTopic(Topics.SURGE, new StringDeserializer(), new StringDeserializer());
        hotspot = cells.cellOf(HOTSPOT);
    }

    @AfterEach
    void tearDown() {
        driver.close();
    }

    private Instant now() {
        return T0.plus(elapsed);
    }

    private Duration elapsed = Duration.ZERO;

    private void tick() {
        elapsed = elapsed.plus(SETTINGS.interval());
        driver.advanceWallClockTime(SETTINGS.interval());
    }

    private void requests(String city, String cell, int n, Instant at) {
        for (int i = 0; i < n; i++) {
            UUID trip = UUID.randomUUID();
            var payload = new TripEvents.TripRequested(trip, UUID.randomUUID(), city, VehicleType.ECONOMY,
                    new TripEvents.Location(HOTSPOT.lat(), HOTSPOT.lng()), new TripEvents.Location(12.93, 77.62), "150.00", "INR", at, cell);
            tripEvents.pipeInput(trip.toString(), JSON.writeValueAsString(EventEnvelope.create(TripEvents.REQUESTED, 1,
                    trip.toString(), "trip-service", payload, Clock.fixed(at, ZoneOffset.UTC))));
        }
    }

    private void supplySample(String city, Map<String, Long> perCell, Instant at) {
        supply.pipeInput(city, JSON.writeValueAsString(Map.of("at", at.toEpochMilli(), "cells", perCell)));
    }

    /** Latest multiplier per cell among the records emitted since the last read. */
    private Map<String, String> emitted() {
        Map<String, String> latest = new HashMap<>();
        for (var record : surge.readKeyValuesToList()) {
            JsonNode v = JSON.readTree(record.value);
            assertThat(record.key).isEqualTo(v.path("cell").asString());
            latest.put(record.key, v.path("multiplier").asString());
        }
        return latest;
    }

    @Test
    void aHotspotSurgesGraduallyAndSpillsIntoItsNeighbours() {
        supplySample("blr", Map.of(hotspot, 2L), now());
        requests("blr", hotspot, 12, now());          // ratio 12 / 2 = 6 -> raw 3.5 -> capped 3.0

        tick();
        Map<String, String> first = emitted();
        List<String> neighbours = h3.gridDisk(hotspot, 1).stream().filter(c -> !c.equals(hotspot)).toList();
        assertThat(neighbours).hasSize(6);
        assertThat(first).containsEntry(hotspot, "2.00");   // EMA: halfway from 1 to 3
        neighbours.forEach(n -> assertThat(first).containsEntry(n, "1.50"));
        assertThat(first).hasSize(7);

        tick();
        Map<String, String> second = emitted();
        assertThat(second).containsEntry(hotspot, "2.50");
        neighbours.forEach(n -> assertThat(second).containsEntry(n, "1.75"));

        tick();
        assertThat(emitted()).as("republished every interval while surging (keeps the Redis TTL fresh)").hasSize(7);
    }

    @Test
    void withoutNewDemandSurgeDecaysAndEachCellIsClearedExactlyOnce() {
        supplySample("blr", Map.of(hotspot, 2L), now());
        requests("blr", hotspot, 12, now());
        tick();
        emitted();

        Map<String, Integer> clears = new HashMap<>();
        for (int i = 0; i < 40; i++) {               // 10 minutes: the window drains, then the EMA decays
            tick();
            for (var record : surge.readKeyValuesToList()) {
                if (JSON.readTree(record.value).path("multiplier").asString().equals("1.00")) {
                    clears.merge(record.key, 1, Integer::sum);
                }
            }
        }
        assertThat(clears.keySet()).containsExactlyInAnyOrderElementsOf(h3.gridDisk(hotspot, 1));
        assertThat(clears.values()).allMatch(n -> n == 1);
        tick();
        assertThat(surge.isEmpty()).as("quiet once back to normal").isTrue();
    }

    @Test
    void enoughSupplyMeansNoSurge() {
        supplySample("blr", Map.of(hotspot, 20L), now());
        requests("blr", hotspot, 12, now());
        tick();
        assertThat(surge.isEmpty()).isTrue();
    }

    @Test
    void staleOrMissingSupplyNeverRaisesSurge() {
        supplySample("blr", Map.of(hotspot, 1L), now().minus(Duration.ofMinutes(2)));
        requests("blr", hotspot, 30, now());
        requests("mys", cells.cellOf(GeoPoint.of(12.2958, 76.6394)), 30, now());   // a city with no sample at all
        tick();
        assertThat(surge.isEmpty()).isTrue();
    }

    @Test
    void oldDemandMalformedEventsAndOtherEventTypesAreIgnored() {
        supplySample("blr", Map.of(hotspot, 1L), now());
        requests("blr", hotspot, 30, now().minus(Duration.ofMinutes(10)));   // replayed history
        tripEvents.pipeInput("x", "{ not json");
        tripEvents.pipeInput("y", JSON.writeValueAsString(EventEnvelope.create(TripEvents.COMPLETED, 1, "y", "trip-service",
                new TripEvents.TripCompleted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "blr", "100.00", "INR", now()),
                Clock.fixed(now(), ZoneOffset.UTC))));
        supply.pipeInput("blr", "garbage");
        tick();
        assertThat(surge.isEmpty()).isTrue();

        requests("blr", hotspot, 4, now());   // the topology is still alive
        tick();
        assertThat(emitted()).containsKey(hotspot);
    }

    @Test
    void eventsFromBeforeQuotesAreLocatedByTheirPickup() {
        supplySample("blr", Map.of(hotspot, 1L), now());
        requests("blr", null, 6, now());      // no pickupCell -> computed from the pickup coordinates
        tick();
        assertThat(emitted()).containsKey(hotspot);
    }
}
