package com.ridedispatch.trip;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.Topics;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * Phase 7: the trace of a ride request survives the outbox. The relay publishes later, on another thread, yet the
 * TripRequested record carries the same trace id the client sent — so consumers continue the rider's trace.
 */
class TracePropagationIntegrationTest extends AbstractTripServiceIntegrationTest {

    @Autowired
    KafkaAdmin kafkaAdmin;

    @Autowired
    JdbcClient jdbc;

    @Test
    void theRideRequestsTraceContinuesThroughTheOutboxIntoKafka() {
        String traceId = HexFormat.of().formatHex(randomBytes(16));
        String clientSpan = HexFormat.of().formatHex(randomBytes(8));
        String quote = QUOTES.sign(quote(rider, point(MG_ROAD), point(KORAMANGALA), VehicleType.ECONOMY, BigDecimal.ONE));

        var r = http.post("/api/v1/rides", Map.of("quote", quote), riderToken,
                Map.of("Idempotency-Key", "key-" + UUID.randomUUID(), "traceparent", "00-" + traceId + "-" + clientSpan + "-01"));
        UUID trip = UUID.fromString(r.text("id"));

        String stored = jdbc.sql("SELECT traceparent FROM outbox WHERE aggregate_id = ? AND event_type = 'TripRequested'")
                .param(trip).query(String.class).single();
        assertThat(stored).as("captured with the row, inside the request").startsWith("00-" + traceId + "-")
                .doesNotContain(clientSpan);   // the server span, a child of the client's

        String header = recordTraceparent(trip);
        assertThat(header).as("the relay published it in the same trace").startsWith("00-" + traceId + "-");
        assertThat(header).as("as a new span (the publish), not the stored one").isNotEqualTo(stored);
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        ThreadLocalRandom.current().nextBytes(b);
        b[0] |= 1;   // never all zeros (invalid in W3C trace context)
        return b;
    }

    private String recordTraceparent(UUID trip) {
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "trace-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.TRIP_EVENTS));
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> rec : consumer.poll(Duration.ofMillis(200))) {
                    Header h = rec.headers().lastHeader("traceparent");
                    if (trip.toString().equals(rec.key()) && rec.value().contains("TripRequested") && h != null) {
                        return new String(h.value(), StandardCharsets.UTF_8);
                    }
                }
            }
        }
        throw new AssertionError("no traced TripRequested for " + trip);
    }
}
