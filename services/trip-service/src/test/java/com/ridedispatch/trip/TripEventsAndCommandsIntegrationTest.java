package com.ridedispatch.trip;

import static com.ridedispatch.common.test.HttpTestClient.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.trip.adapter.out.messaging.OutboxRelay;
import com.ridedispatch.trip.application.TripCommandService;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaAdmin;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Transactional outbox → Kafka, dispatcher commands, and the stuck-search reconciler. */
class TripEventsAndCommandsIntegrationTest extends AbstractTripServiceIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private TripCommandService commands;

    private KafkaConsumer<String, String> consumer;
    private String dispatcherToken;

    @BeforeEach
    void setUp() {
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of(Topics.TRIP_EVENTS));
        dispatcherToken = TOKENS.token(UUID.randomUUID(), "DISPATCHER");
    }

    @AfterEach
    void tearDown() {
        consumer.close();
    }

    /** Every record polled so far, by trip — nothing is discarded while waiting for a particular trip. */
    private final Map<String, List<JsonNode>> received = new java.util.HashMap<>();

    private void poll(Duration timeout) {
        for (ConsumerRecord<String, String> r : consumer.poll(timeout)) {
            JsonNode envelope = JSON.readTree(r.value());
            assertThat(new String(r.headers().lastHeader("rd-event-id").value())).isEqualTo(envelope.path("eventId").asString());
            received.computeIfAbsent(r.key(), k -> new ArrayList<>()).add(envelope);
        }
    }

    /** Polls until {@code count} events for the trip arrived (or the timeout passed), returning them in order. */
    private List<JsonNode> eventsFor(UUID tripId, int count) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline && received.getOrDefault(tripId.toString(), List.of()).size() < count) {
            poll(Duration.ofMillis(200));
        }
        return List.copyOf(received.getOrDefault(tripId.toString(), List.of()));
    }

    private static List<String> types(List<JsonNode> events) {
        return events.stream().map(e -> e.path("eventType").asString()).toList();
    }

    private Response assign(UUID tripId, UUID driverId, String token) {
        return http.post("/internal/v1/trips/" + tripId + "/assignment", Map.of("driverId", driverId.toString()), token);
    }

    // ------------------------------------------------------------------ outbox

    @Test
    void everyStateChangeIsPublishedInOrderWithTheTripAsKey() {
        UUID tripId = newRide();
        UUID driver = UUID.randomUUID();
        assertThat(assign(tripId, driver, dispatcherToken).status()).isEqualTo(200);
        http.post("/api/v1/rides/" + tripId + "/cancel", Map.of("reason", "changed plans"), riderToken);

        List<JsonNode> events = eventsFor(tripId, 3);

        assertThat(types(events)).containsExactly("TripRequested", "TripDriverAssigned", "TripCancelled");
        JsonNode requested = events.get(0);
        assertThat(requested.path("producer").asString()).isEqualTo("trip-service");
        assertThat(requested.path("aggregateId").asString()).isEqualTo(tripId.toString());
        assertThat(requested.path("payload").path("riderId").asString()).isEqualTo(rider.toString());
        assertThat(requested.path("payload").path("vehicleType").asString()).isEqualTo("ECONOMY");
        assertThat(requested.path("payload").path("pickup").path("lat").asDouble()).isEqualTo(12.9756);
        assertThat(events.get(1).path("payload").path("driverId").asString()).isEqualTo(driver.toString());
        JsonNode cancelled = events.get(2).path("payload");
        assertThat(cancelled.path("previousStatus").asString()).as("tells dispatch to release the driver").isEqualTo("DRIVER_ASSIGNED");
        assertThat(cancelled.path("driverId").asString()).isEqualTo(driver.toString());
        assertThat(cancelled.path("cancelledBy").asString()).isEqualTo("RIDER");
    }

    @Test
    void eventsAreWrittenInTheSameTransactionAsTheStateChange() {
        UUID tripId = newRide();
        long transitions = count("SELECT count(*) FROM trip_transitions WHERE trip_id = :id", tripId);
        long outboxRows = count("SELECT count(*) FROM outbox WHERE aggregate_id = :id", tripId);
        assertThat(outboxRows).isEqualTo(transitions).isEqualTo(1);

        // A rejected command (assigning a cancelled trip) changes nothing and emits nothing.
        http.post("/api/v1/rides/" + tripId + "/cancel", null, riderToken);
        assertThat(assign(tripId, UUID.randomUUID(), dispatcherToken).status()).isEqualTo(409);
        assertThat(count("SELECT count(*) FROM outbox WHERE aggregate_id = :id", tripId)).isEqualTo(2);
    }

    @Test
    void concurrentRelaysPublishEachEventExactlyOnce() throws Exception {
        List<UUID> tripIds = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            rider = UUID.randomUUID();
            riderToken = TOKENS.token(rider, "RIDER");
            tripIds.add(newRide());
        }
        runConcurrently(4, i -> relay.drain());   // racing the scheduled relay as well

        for (UUID tripId : tripIds) {
            assertThat(eventsFor(tripId, 1)).hasSize(1);
        }
        // No duplicates arrive later either (the advisory lock serializes relays; rows are marked in the same TX).
        for (int i = 0; i < 5; i++) {
            poll(Duration.ofMillis(200));
        }
        for (UUID tripId : tripIds) {
            assertThat(received.get(tripId.toString())).as("trip %s published once", tripId).hasSize(1);
        }
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL AND aggregate_id = ANY(:ids)")
                .param("ids", tripIds.toArray(UUID[]::new)).query(Long.class).single()).isZero();
    }

    // ------------------------------------------------------------------ dispatcher commands

    @Test
    void onlyTheDispatcherServiceMayAssign() {
        UUID tripId = newRide();
        assertThat(assign(tripId, UUID.randomUUID(), riderToken).status()).isEqualTo(403);
        assertThat(assign(tripId, UUID.randomUUID(), TOKENS.token(UUID.randomUUID(), "DRIVER")).status()).isEqualTo(403);
        assertThat(assign(tripId, UUID.randomUUID(), null).status()).isEqualTo(401);
    }

    @Test
    void assignmentIsIdempotentAndFirstDriverWins() {
        UUID tripId = newRide();
        UUID driver = UUID.randomUUID();

        Response first = assign(tripId, driver, dispatcherToken);
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.text("status")).isEqualTo("DRIVER_ASSIGNED");
        assertThat(assign(tripId, driver, dispatcherToken).status()).as("retry after a timeout").isEqualTo(200);

        Response other = assign(tripId, UUID.randomUUID(), dispatcherToken);
        assertThat(other.status()).isEqualTo(409);
        assertThat(other.text("code")).isEqualTo("TRIP_NOT_ASSIGNABLE");
        assertThat(other.text("currentStatus")).isEqualTo("DRIVER_ASSIGNED");
        assertThat(types(eventsFor(tripId, 3))).as("the retry emitted no second event").containsExactly("TripRequested", "TripDriverAssigned");
    }

    @Test
    void aDriverOnAnotherActiveTripCannotBeAssigned() {
        UUID driver = UUID.randomUUID();
        UUID first = newRide();
        assertThat(assign(first, driver, dispatcherToken).status()).isEqualTo(200);
        rider = UUID.randomUUID();
        riderToken = TOKENS.token(rider, "RIDER");
        UUID second = newRide();

        Response busy = assign(second, driver, dispatcherToken);

        assertThat(busy.status()).isEqualTo(409);
        assertThat(busy.text("code")).isEqualTo("DRIVER_BUSY");
    }

    @Test
    void concurrentAssignmentsOfOneTripToDifferentDriversPickExactlyOne() throws Exception {
        UUID tripId = newRide();
        List<Response> results = runConcurrently(8, i -> assign(tripId, UUID.randomUUID(), dispatcherToken));
        assertThat(results).filteredOn(r -> r.status() == 200).hasSize(1);
        assertThat(results).filteredOn(r -> r.status() == 409).hasSize(7);
    }

    @Test
    void noDriverFoundIsIdempotentAndRefusedOnceAssigned() {
        UUID tripId = newRide();
        Response closed = http.post("/internal/v1/trips/" + tripId + "/no-driver-found", null, dispatcherToken);
        assertThat(closed.status()).isEqualTo(200);
        assertThat(closed.text("status")).isEqualTo("NO_DRIVER_FOUND");
        assertThat(http.post("/internal/v1/trips/" + tripId + "/no-driver-found", null, dispatcherToken).status()).isEqualTo(200);
        assertThat(types(eventsFor(tripId, 2))).containsExactly("TripRequested", "TripNoDriverFound");

        rider = UUID.randomUUID();
        riderToken = TOKENS.token(rider, "RIDER");
        UUID assigned = newRide();
        assign(assigned, UUID.randomUUID(), dispatcherToken);
        assertThat(http.post("/internal/v1/trips/" + assigned + "/no-driver-found", null, dispatcherToken).status()).isEqualTo(409);
    }

    @Test
    void unknownTripsAre404() {
        assertThat(assign(UUID.randomUUID(), UUID.randomUUID(), dispatcherToken).status()).isEqualTo(404);
    }

    // ------------------------------------------------------------------ reconciler

    @Test
    void searchesStuckLongerThanTheLimitAreClosed() {
        UUID tripId = newRide();
        clock.advance(Duration.ofMinutes(4));

        assertThat(commands.closeStuckSearches()).isGreaterThanOrEqualTo(1);

        assertThat(http.get("/api/v1/rides/" + tripId, riderToken).text("status")).isEqualTo("NO_DRIVER_FOUND");
        assertThat(types(eventsFor(tripId, 2))).containsExactly("TripRequested", "TripNoDriverFound");
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }
}
