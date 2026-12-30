package com.ridedispatch.location.adapter.in.messaging;

import com.ridedispatch.common.events.DriverLocationPing;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.location.application.LocationService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumes location pings in batches (records are keyed by driver id, so each driver's pings arrive in order on one
 * partition). Malformed records go to the dead-letter topic on the same partition instead of blocking the stream.
 * Infrastructure failures (Redis down) propagate, and the container's error handler retries the batch with backoff.
 */
@Component
class LocationPingListener {

    private static final Logger log = LoggerFactory.getLogger(LocationPingListener.class);
    static final String DEAD_LETTER_TOPIC = Topics.deadLetterOf(Topics.DRIVER_LOCATION);

    private final LocationService locations;
    private final JsonMapper jsonMapper;
    private final KafkaTemplate<String, String> kafka;
    private final io.micrometer.core.instrument.Counter deadLetters;

    LocationPingListener(LocationService locations, JsonMapper jsonMapper, KafkaTemplate<String, String> kafka,
            io.micrometer.core.instrument.MeterRegistry meters) {
        this.locations = locations;
        this.jsonMapper = jsonMapper;
        this.kafka = kafka;
        this.deadLetters = com.ridedispatch.common.observability.kafka.DeadLetters.counter(meters,
                com.ridedispatch.common.events.Topics.DRIVER_LOCATION);
    }

    @KafkaListener(topics = Topics.DRIVER_LOCATION, batch = "true")
    void onPings(List<ConsumerRecord<String, String>> records) throws Exception {
        List<DriverLocationPing> pings = new ArrayList<>(records.size());
        for (ConsumerRecord<String, String> record : records) {
            try {
                pings.add(jsonMapper.readValue(record.value(), DriverLocationPing.class));
            } catch (JacksonException | IllegalArgumentException | NullPointerException e) {
                deadLetter(record, e);
            }
        }
        LocationService.BatchResult result = locations.applyPings(pings);
        if (log.isDebugEnabled()) {
            log.debug("Applied ping batch: {}", result);
        }
    }

    private void deadLetter(ConsumerRecord<String, String> record, Exception cause) throws Exception {
        log.warn("Malformed ping at {}-{}@{} sent to {}: {}", record.topic(), record.partition(), record.offset(),
                DEAD_LETTER_TOPIC, cause.getMessage());
        ProducerRecord<String, String> dlt = new ProducerRecord<>(DEAD_LETTER_TOPIC, record.partition(), record.key(), record.value());
        dlt.headers().add("rd-dlt-reason", String.valueOf(cause.getMessage()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        kafka.send(dlt).get(10, TimeUnit.SECONDS);
        deadLetters.increment();
    }
}
