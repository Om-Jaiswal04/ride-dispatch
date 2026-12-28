package com.ridedispatch.trip;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.trip.domain.FareCard;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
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
import org.springframework.kafka.core.KafkaAdmin;
import tools.jackson.databind.json.JsonMapper;

/** Phase 4: the driver's side of a trip — arrive, start with the rider's code, complete; cancellations and fees. */
class TripLifecycleIntegrationTest extends AbstractTripServiceIntegrationTest {

    @Autowired
    KafkaAdmin kafkaAdmin;

    private UUID driver;
    private String driverToken;
    private String dispatcherToken;

    @BeforeEach
    void setUp() {
        driver = UUID.randomUUID();
        driverToken = TOKENS.token(driver, "DRIVER");
        dispatcherToken = TOKENS.token(UUID.randomUUID(), "DISPATCHER");
    }

    private UUID assignedRide() {
        UUID trip = newRide();
        Response r = http.post("/internal/v1/trips/" + trip + "/assignment", Map.of("driverId", driver.toString()), dispatcherToken);
        assertThat(r.status()).isEqualTo(200);
        return trip;
    }

    private String startCodeSeenByRider(UUID trip) {
        return http.get("/api/v1/rides/" + trip, riderToken).text("startCode");
    }

    private Response driverPost(UUID trip, String action, Object body) {
        return http.post("/api/v1/rides/" + trip + "/" + action, body, driverToken);
    }

    @Test
    void aFullTripFromAssignmentToCompletion() {
        UUID trip = assignedRide();

        String code = startCodeSeenByRider(trip);
        assertThat(code).as("the rider sees the code").matches("[0-9]{4}");
        assertThat(http.get("/api/v1/rides/" + trip, driverToken).body().has("startCode")).as("the driver never does").isFalse();

        assertThat(driverPost(trip, "arrived", null).text("status")).isEqualTo("DRIVER_ARRIVED");
        Response started = driverPost(trip, "start", Map.of("code", code));
        assertThat(started.status()).isEqualTo(200);
        assertThat(started.text("status")).isEqualTo("IN_PROGRESS");

        Map<String, Object> end = Map.of("lat", 12.9300, "lng", 77.6300);
        Response completed = driverPost(trip, "complete", Map.of("end", end));
        assertThat(completed.text("status")).isEqualTo("COMPLETED");
        double meters = GeoPoint.of(12.9756, 77.6066).distanceMetersTo(GeoPoint.of(12.93, 77.63));
        Money expected = new FareCard(Money.of("40.00", "INR"), Money.of("12.00", "INR"), Money.of("60.00", "INR"))
                .estimate(meters * 1.35, new BigDecimal("1.00"));
        assertThat(completed.body().path("finalFare").path("amount").asString()).isEqualTo(expected.amount().toPlainString());
        assertThat(completed.body().path("end").path("lat").asDouble()).isEqualTo(12.93);

        assertThat(eventTypes(trip, 5)).containsExactly(
                "TripRequested", "TripDriverAssigned", "TripDriverArrived", "TripStarted", "TripCompleted");
    }

    @Test
    void wrongCodesAreCountedAcrossRequestsAndLockTheStart() {
        UUID trip = assignedRide();
        driverPost(trip, "arrived", null);
        String code = startCodeSeenByRider(trip);
        String wrong = code.equals("0000") ? "1111" : "0000";

        Response first = driverPost(trip, "start", Map.of("code", wrong));
        assertThat(first.status()).isEqualTo(422);
        assertThat(first.text("code")).isEqualTo("INVALID_START_CODE");
        assertThat(first.body().path("remainingAttempts").asInt()).isEqualTo(4);
        for (int i = 0; i < 4; i++) {
            driverPost(trip, "start", Map.of("code", wrong));
        }
        Response locked = driverPost(trip, "start", Map.of("code", code));
        assertThat(locked.status()).as("even the right code, once locked").isEqualTo(409);
        assertThat(locked.text("code")).isEqualTo("START_CODE_LOCKED");
        assertThat(driverPost(trip, "start", Map.of("code", "12a4")).status()).as("malformed").isEqualTo(400);
    }

    @Test
    void onlyTheAssignedDriverCanActAndOnlyAsADriver() {
        UUID trip = assignedRide();
        assertThat(http.post("/api/v1/rides/" + trip + "/arrived", null, TOKENS.token(UUID.randomUUID(), "DRIVER")).status())
                .as("another driver").isEqualTo(404);
        assertThat(http.post("/api/v1/rides/" + trip + "/arrived", null, riderToken).status()).as("a rider").isEqualTo(403);
        Response tooEarly = driverPost(trip, "complete", null);
        assertThat(tooEarly.status()).isEqualTo(409);
        assertThat(tooEarly.text("currentStatus")).isEqualTo("DRIVER_ASSIGNED");
    }

    @Test
    void aDriverCancellingBeforeArrivalSendsTheRideBackToSearch() {
        UUID trip = assignedRide();

        Response r = http.post("/api/v1/rides/" + trip + "/cancel", Map.of("reason", "flat tyre"), driverToken);

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.text("status")).isEqualTo("SEARCHING");
        assertThat(r.body().has("driverId")).isFalse();
        assertThat(startCodeSeenByRider(trip)).as("old code invalidated").isEmpty();
        List<String> types = eventTypes(trip, 3);
        assertThat(types).containsExactly("TripRequested", "TripDriverAssigned", "TripReturnedToSearching");
    }

    @Test
    void aDriverCancellingAfterArrivalEndsTheRideAsANoShow() {
        UUID trip = assignedRide();
        driverPost(trip, "arrived", null);
        Response r = http.post("/api/v1/rides/" + trip + "/cancel", Map.of("reason", "rider no-show"), driverToken);
        assertThat(r.text("status")).isEqualTo("CANCELLED");
        assertThat(r.text("cancelledBy")).isEqualTo("DRIVER");
        assertThat(r.body().has("cancellationFee")).isFalse();
    }

    @Test
    void ridersPayTheCityFeeOnlyForLateCancellations() {
        UUID early = assignedRide();
        clock.advance(Duration.ofSeconds(90));
        assertThat(http.post("/api/v1/rides/" + early + "/cancel", null, riderToken).body().has("cancellationFee"))
                .as("within the free window").isFalse();

        driver = UUID.randomUUID();
        UUID late = assignedRide();
        clock.advance(Duration.ofMinutes(3));
        Response cancelled = http.post("/api/v1/rides/" + late + "/cancel", null, riderToken);
        assertThat(cancelled.body().path("cancellationFee").path("amount").asString()).isEqualTo("50.00");
        assertThat(cancelled.body().path("cancellationFee").path("currency").asString()).isEqualTo("INR");
    }

    private List<String> eventTypes(UUID trip, int expected) {
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "lifecycle-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        JsonMapper json = JsonMapper.builder().build();
        List<String> types = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.TRIP_EVENTS));
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline && types.size() < expected) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(200))) {
                    if (trip.toString().equals(r.key())) {
                        types.add(json.readTree(r.value()).path("eventType").asString());
                    }
                }
            }
        }
        return types;
    }
}
