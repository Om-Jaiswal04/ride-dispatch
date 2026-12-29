package com.ridedispatch.trip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.PaymentEvents;
import com.ridedispatch.common.events.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Phase 6: the trip side of the payment saga, driven through payment.events.v1. */
class PaymentOutcomesIntegrationTest extends AbstractTripServiceIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    KafkaAdmin kafkaAdmin;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Autowired
    JdbcClient jdbc;

    private UUID driver;
    private String driverToken;

    @BeforeEach
    void setUp() {
        listeners.getListenerContainers().forEach(c -> ContainerTestUtils.waitForAssignment(c, 3));
        driver = UUID.randomUUID();
        driverToken = TOKENS.token(driver, "DRIVER");
    }

    private void send(String type, UUID trip, Object payload) {
        EventEnvelope<?> envelope = EventEnvelope.create(type, 1, trip.toString(), "payment-service", payload, java.time.Clock.systemUTC());
        try {
            kafka.send(Topics.PAYMENT_EVENTS, trip.toString(), JSON.writeValueAsString(envelope)).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void declined(UUID trip) {
        send(PaymentEvents.FAILED, trip, new PaymentEvents.PaymentFailed(trip, rider, PaymentEvents.STAGE_AUTHORIZE, "insufficient_funds",
                Instant.now()));
    }

    private UUID assignedRide() {
        UUID trip = newRide();
        http.post("/internal/v1/trips/" + trip + "/assignment", Map.of("driverId", driver.toString()),
                TOKENS.token(UUID.randomUUID(), "DISPATCHER"));
        return trip;
    }

    private String rideField(UUID trip, String field) {
        return http.get("/api/v1/rides/" + trip, riderToken).text(field);
    }

    @Test
    void aDeclinedHoldCancelsTheRideAndTellsDispatchToReleaseTheDriver() {
        UUID trip = assignedRide();

        declined(trip);

        await().atMost(Duration.ofSeconds(15)).until(() -> rideField(trip, "status").equals("CANCELLED"));
        assertThat(rideField(trip, "cancelledBy")).isEqualTo("SYSTEM");
        assertThat(rideField(trip, "cancelReason")).isEqualTo("payment declined: insufficient_funds");
        assertThat(rideField(trip, "paymentStatus")).isEqualTo("FAILED");
        assertThat(http.get("/api/v1/rides/" + trip, riderToken).body().has("cancellationFee")).isFalse();

        JsonNode cancelled = tripEvent(trip, "TripCancelled");
        assertThat(cancelled.path("driverId").asString()).as("dispatch releases this driver").isEqualTo(driver.toString());
        assertThat(cancelled.path("cancelledBy").asString()).isEqualTo("SYSTEM");

        declined(trip);   // redelivery
        await().pollDelay(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).until(() -> true);
        assertThat(jdbc.sql("SELECT count(*) FROM trip_transitions WHERE trip_id = ? AND to_status = 'CANCELLED'").param(trip)
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aRideAlreadyUnderWayIsNotStoppedForAPaymentProblem() {
        UUID trip = assignedRide();
        http.post("/api/v1/rides/" + trip + "/arrived", null, driverToken);
        http.post("/api/v1/rides/" + trip + "/start", Map.of("code", rideField(trip, "startCode")), driverToken);

        declined(trip);

        await().atMost(Duration.ofSeconds(15)).until(() -> "FAILED".equals(rideField(trip, "paymentStatus")));
        assertThat(rideField(trip, "status")).isEqualTo("IN_PROGRESS");
    }

    @Test
    void thePaymentStatusOnlyMovesForward() {
        UUID trip = newRide();
        send(PaymentEvents.AUTHORIZED, trip, new PaymentEvents.PaymentAuthorized(trip, rider, "120.00", "INR", Instant.now()));
        await().atMost(Duration.ofSeconds(15)).until(() -> "AUTHORIZED".equals(rideField(trip, "paymentStatus")));
        send(PaymentEvents.CAPTURED, trip, new PaymentEvents.PaymentCaptured(trip, rider, "95.00", "INR", null, Instant.now()));
        await().atMost(Duration.ofSeconds(15)).until(() -> "CAPTURED".equals(rideField(trip, "paymentStatus")));

        send(PaymentEvents.AUTHORIZED, trip, new PaymentEvents.PaymentAuthorized(trip, rider, "120.00", "INR", Instant.now()));   // late redelivery
        send(PaymentEvents.VOIDED, trip, new PaymentEvents.PaymentVoided(trip, rider, Instant.now()));
        send(PaymentEvents.CAPTURED, trip, new PaymentEvents.PaymentCaptured(trip, rider, "95.00", "INR", null, Instant.now()));
        await().pollDelay(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).until(() -> true);
        assertThat(rideField(trip, "paymentStatus")).as("a final status is final").isEqualTo("CAPTURED");
    }

    private JsonNode tripEvent(UUID trip, String type) {
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "outcomes-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.TRIP_EVENTS));
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(200))) {
                    JsonNode envelope = JSON.readTree(r.value());
                    if (trip.toString().equals(r.key()) && envelope.path("eventType").asString().equals(type)) {
                        return envelope.path("payload");
                    }
                }
            }
        }
        throw new AssertionError("no " + type + " for " + trip);
    }
}
