package com.ridedispatch.realtime;

import com.ridedispatch.common.events.DriverLocationPing;
import com.ridedispatch.common.events.EventHeaders;
import com.ridedispatch.common.events.Topics;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes pings keyed by driver id (per-driver ordering on one partition). Fire-and-forget by design: a lost ping
 * is superseded by the next one seconds later, so the connection never waits for broker acks, and a Kafka outage
 * degrades to dropped (counted) pings instead of stalled drivers.
 */
@Component
class PingPublisher {

    private static final Logger log = LoggerFactory.getLogger(PingPublisher.class);
    private static final byte[] EVENT_TYPE = DriverLocationPing.EVENT_TYPE.getBytes(StandardCharsets.UTF_8);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper jsonMapper;
    private final RealtimeMetrics metrics;

    @Autowired
    PingPublisher(ProducerFactory<String, String> producers, JsonMapper jsonMapper, RealtimeMetrics metrics) {
        this(untraced(producers), jsonMapper, metrics);
    }

    PingPublisher(KafkaTemplate<String, String> kafka, JsonMapper jsonMapper, RealtimeMetrics metrics) {
        this.kafka = kafka;
        this.jsonMapper = jsonMapper;
        this.metrics = metrics;
    }

    /**
     * Telemetry is not traced. A span per ping (12k/s at load) cost a quarter of the gateway's CPU and produced
     * orphan spans: location-service consumes pings in batches, which start no per-record spans. Notifications and
     * every other message keep tracing. Same producer (Boot's factory shares one) and settings; no per-failure
     * ERROR log either: failures are counted as dropped pings, and an outage must not log 12k lines a second.
     */
    static KafkaTemplate<String, String> untraced(ProducerFactory<String, String> producers) {
        KafkaTemplate<String, String> template = new KafkaTemplate<>(producers);
        template.setObservationEnabled(false);
        template.setProducerListener(null);
        return template;
    }

    /**
     * Completes once the record is handed to the producer (not when it is acknowledged). Runs off the event loop:
     * {@code KafkaProducer#send} can block up to {@code max.block.ms} when metadata is missing or the buffer is full.
     */
    Mono<Void> publish(DriverLocationPing ping) {
        return Mono.fromRunnable(() -> {
                    ProducerRecord<String, String> record = new ProducerRecord<>(
                            Topics.DRIVER_LOCATION, ping.driverId().toString(), jsonMapper.writeValueAsString(ping));
                    record.headers().add(EventHeaders.EVENT_TYPE, EVENT_TYPE);
                    kafka.send(record).whenComplete((result, error) -> {
                        if (error == null) {
                            metrics.published.increment();
                        } else {
                            metrics.dropped.increment();
                            log.debug("Dropped ping of driver {}: {}", ping.driverId(), error.toString());
                        }
                    });
                })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(error -> {
                    metrics.dropped.increment();
                    log.debug("Dropped ping of driver {}: {}", ping.driverId(), error.toString());
                    return Mono.empty();
                })
                .then();
    }
}
