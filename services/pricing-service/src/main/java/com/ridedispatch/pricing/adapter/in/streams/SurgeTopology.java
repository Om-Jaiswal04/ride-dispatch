package com.ridedispatch.pricing.adapter.in.streams;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.pricing.application.Cells;
import com.ridedispatch.pricing.application.SurgeSettings;
import com.ridedispatch.pricing.domain.SurgeModel;
import java.util.List;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.Repartitioned;
import org.apache.kafka.streams.state.Stores;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The surge topology (ADR-0019):
 *
 * <pre>
 *   trip.events.v1 ──TripRequested──► demand {cell, at} ─┐
 *                                                         ├─► repartition by CITY ─► SurgeProcessor ─► surge.v1 (key cell)
 *   surge.supply.v1 ── supply sample {cells, at} ─────────┘     (state: demand buckets, supply, smoothed, published;
 *                                                                wall-clock punctuation recomputes and decays)
 * </pre>
 *
 * Partitioned by city, not by cell: spreading surge to neighbouring cells needs all of a city's cells in one task.
 * Malformed input is skipped, never fatal.
 */
public final class SurgeTopology {

    static final String DEMAND_STORE = "surge-demand";
    static final String SUPPLY_STORE = "surge-supply";
    static final String SMOOTHED_STORE = "surge-smoothed";
    static final String PUBLISHED_STORE = "surge-published";
    static final String REPARTITION = "surge-by-city";

    private SurgeTopology() {
    }

    public static void define(StreamsBuilder builder, SurgeSettings settings, SurgeModel model, Cells cells) {
        JsonMapper json = JsonMapper.builder().build();
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(DEMAND_STORE), Serdes.String(), Serdes.Long()));
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(SUPPLY_STORE), Serdes.String(), Serdes.String()));
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(SMOOTHED_STORE), Serdes.String(), Serdes.Double()));
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(PUBLISHED_STORE), Serdes.String(), Serdes.String()));

        KStream<String, String> demand = builder.stream(Topics.TRIP_EVENTS, Consumed.with(Serdes.String(), Serdes.String()))
                .flatMap((tripId, value) -> demandRecord(json, cells, value));
        KStream<String, String> supply = builder.stream(Topics.SURGE_SUPPLY, Consumed.with(Serdes.String(), Serdes.String()))
                .flatMap((city, value) -> supplyRecord(json, city, value));

        demand.merge(supply)
                .repartition(Repartitioned.<String, String>as(REPARTITION).withKeySerde(Serdes.String()).withValueSerde(Serdes.String())
                        .withNumberOfPartitions(settings.partitions()))
                .process(() -> new SurgeProcessor(settings, model, cells), DEMAND_STORE, SUPPLY_STORE, SMOOTHED_STORE, PUBLISHED_STORE)
                .to(Topics.SURGE, Produced.with(Serdes.String(), Serdes.String()));
    }

    /** TripRequested → (city, {"k":"d","cell":..,"at":ms}); anything else → nothing. */
    static List<KeyValue<String, String>> demandRecord(JsonMapper json, Cells cells, String value) {
        try {
            JsonNode envelope = json.readTree(value);
            if (!TripEvents.REQUESTED.equals(envelope.path("eventType").asString(""))) {
                return List.of();
            }
            JsonNode p = envelope.path("payload");
            String city = p.path("cityId").asString("");
            String cell = p.path("pickupCell").asString("");
            if (cell.isEmpty()) {   // events from before Phase 5 carry no cell
                cell = cells.cellOf(GeoPoint.of(p.path("pickup").path("lat").asDouble(), p.path("pickup").path("lng").asDouble()));
            }
            long at = java.time.Instant.parse(p.path("requestedAt").asString()).toEpochMilli();
            if (city.isEmpty()) {
                return List.of();
            }
            ObjectNode out = json.createObjectNode().put("k", "d").put("cell", cell).put("at", at);
            return List.of(KeyValue.pair(city, out.toString()));
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** A supply sample keyed by city → (city, {"k":"s", ...sample}). */
    static List<KeyValue<String, String>> supplyRecord(JsonMapper json, String city, String value) {
        try {
            JsonNode sample = json.readTree(value);
            if (city == null || city.isEmpty() || !sample.path("cells").isObject() || !sample.path("at").isNumber()) {
                return List.of();
            }
            ObjectNode out = ((ObjectNode) sample).put("k", "s");
            return List.of(KeyValue.pair(city, out.toString()));
        } catch (RuntimeException e) {
            return List.of();
        }
    }
}
