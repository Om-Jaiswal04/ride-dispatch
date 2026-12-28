package com.ridedispatch.pricing.adapter.in.streams;

import com.ridedispatch.pricing.application.Cells;
import com.ridedispatch.pricing.application.SurgeSettings;
import com.ridedispatch.pricing.domain.SurgeModel;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One task's cities. Inputs only update state; a wall-clock punctuation recomputes every city (so surge decays even
 * when no events arrive) and publishes each surging cell — every interval, which keeps its Redis TTL fresh — plus
 * one final 1.00 when a cell stops surging.
 *
 * <p>Store keys: demand {@code city|cell|minute} → count; supply {@code city} → latest sample; smoothed and published
 * {@code city|cell}.
 */
final class SurgeProcessor implements Processor<String, String, String, String> {

    private static final StringSerializer KEYS = new StringSerializer();

    private final SurgeSettings settings;
    private final SurgeModel model;
    private final Cells cells;
    private final JsonMapper json = JsonMapper.builder().build();
    private ProcessorContext<String, String> context;
    private KeyValueStore<String, Long> demand;
    private KeyValueStore<String, String> supply;
    private KeyValueStore<String, Double> smoothed;
    private KeyValueStore<String, String> published;

    SurgeProcessor(SurgeSettings settings, SurgeModel model, Cells cells) {
        this.settings = settings;
        this.model = model;
        this.cells = cells;
    }

    @Override
    public void init(ProcessorContext<String, String> context) {
        this.context = context;
        this.demand = context.getStateStore(SurgeTopology.DEMAND_STORE);
        this.supply = context.getStateStore(SurgeTopology.SUPPLY_STORE);
        this.smoothed = context.getStateStore(SurgeTopology.SMOOTHED_STORE);
        this.published = context.getStateStore(SurgeTopology.PUBLISHED_STORE);
        context.schedule(settings.interval(), PunctuationType.WALL_CLOCK_TIME, this::punctuate);
    }

    @Override
    public void process(Record<String, String> record) {
        String city = record.key();
        if (city == null || record.value() == null) {
            return;
        }
        JsonNode value = json.readTree(record.value());
        if ("d".equals(value.path("k").asString())) {
            long at = value.path("at").asLong();
            long now = context.currentSystemTimeMs();
            if (at <= now - settings.window().toMillis() || at > now + 60_000) {
                return;   // a replay of old demand (or a clock far off) is not current demand
            }
            String key = city + "|" + value.path("cell").asString() + "|" + at / 60_000;
            Long count = demand.get(key);
            demand.put(key, count == null ? 1L : count + 1);
        } else {
            supply.put(city, record.value());
        }
    }

    void punctuate(long now) {
        Set<String> cities = new HashSet<>();
        try (KeyValueIterator<String, String> it = supply.all()) {
            it.forEachRemaining(kv -> cities.add(kv.key));
        }
        for (KeyValueStore<String, ?> store : List.of(demand, smoothed, published)) {
            try (KeyValueIterator<String, ?> it = store.all()) {
                it.forEachRemaining(kv -> cities.add(kv.key.substring(0, kv.key.indexOf('|'))));
            }
        }
        cities.forEach(city -> recompute(city, now));
    }

    private void recompute(String city, long now) {
        String prefix = city + "|";
        long oldestMinute = (now - settings.window().toMillis()) / 60_000;
        Map<String, Long> demandByCell = new HashMap<>();
        List<String> expired = new ArrayList<>();
        try (KeyValueIterator<String, Long> it = demand.prefixScan(prefix, KEYS)) {
            while (it.hasNext()) {
                KeyValue<String, Long> kv = it.next();
                String[] parts = kv.key.split("\\|");
                if (Long.parseLong(parts[2]) <= oldestMinute) {
                    expired.add(kv.key);
                } else {
                    demandByCell.merge(parts[1], kv.value, Long::sum);
                }
            }
        }
        expired.forEach(demand::delete);

        Map<String, Long> supplyByCell = new HashMap<>();
        boolean supplyKnown = false;
        String sample = supply.get(city);
        if (sample != null) {
            JsonNode node = json.readTree(sample);
            supplyKnown = now - node.path("at").asLong() <= settings.supplyStaleAfter().toMillis();
            node.path("cells").properties().forEach(e -> supplyByCell.put(e.getKey(), e.getValue().asLong()));
        }

        Map<String, Double> previous = new HashMap<>();
        try (KeyValueIterator<String, Double> it = smoothed.prefixScan(prefix, KEYS)) {
            it.forEachRemaining(kv -> previous.put(kv.key.substring(prefix.length()), kv.value));
        }

        SurgeModel.Step step = model.step(demandByCell, supplyByCell, previous, cells::disk, supplyKnown);

        previous.keySet().stream().filter(cell -> !step.smoothed().containsKey(cell)).forEach(cell -> smoothed.delete(prefix + cell));
        step.smoothed().forEach((cell, value) -> smoothed.put(prefix + cell, value));

        String at = Instant.ofEpochMilli(now).toString();
        List<String> wasPublished = new ArrayList<>();
        try (KeyValueIterator<String, String> it = published.prefixScan(prefix, KEYS)) {
            it.forEachRemaining(kv -> wasPublished.add(kv.key.substring(prefix.length())));
        }
        for (String cell : wasPublished) {
            if (!step.effective().containsKey(cell)) {
                forward(city, cell, BigDecimal.ONE.setScale(2), at);
                published.delete(prefix + cell);
            }
        }
        step.effective().forEach((cell, multiplier) -> {
            forward(city, cell, multiplier, at);
            published.put(prefix + cell, multiplier.toPlainString());
        });
    }

    private void forward(String city, String cell, BigDecimal multiplier, String at) {
        String value = json.createObjectNode().put("city", city).put("cell", cell).put("multiplier", multiplier.toPlainString())
                .put("at", at).toString();
        context.forward(new Record<>(cell, value, context.currentSystemTimeMs()));
    }
}
