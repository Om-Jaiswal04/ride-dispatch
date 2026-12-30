package com.ridedispatch.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ridedispatch.common.events.DriverLocationPing;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.common.test.KafkaContainerConfig;
import com.ridedispatch.common.test.MutableClock;
import com.ridedispatch.common.test.RedisContainerConfig;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.location.application.LocationService;
import com.ridedispatch.location.application.StaleDriverSweeper;
import com.ridedispatch.driverstate.DriverStatus;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"rd.location.sweeper.enabled=false", "spring.kafka.consumer.auto-offset-reset=earliest"})
@Import({RedisContainerConfig.class, KafkaContainerConfig.class, LocationServiceIntegrationTest.TestBeans.class})
class LocationServiceIntegrationTest {

    static final int PARTITIONS = 3;

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        @Primary
        MutableClock testClock() {
            return MutableClock.startingNow();
        }

        @Bean
        NewTopic pingsTopic() {
            return new NewTopic(Topics.DRIVER_LOCATION, PARTITIONS, (short) 1);
        }

        @Bean
        NewTopic notificationsTopic() {
            return new NewTopic(Topics.NOTIFICATIONS, PARTITIONS, (short) 1);
        }

        @Bean
        NewTopic pingsDeadLetterTopic() {
            return new NewTopic(Topics.deadLetterOf(Topics.DRIVER_LOCATION), PARTITIONS, (short) 1);
        }
    }

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, Object> MG_ROAD = Map.of("lat", 12.9756, "lng", 77.6066);

    @DynamicPropertySource
    static void jwks(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @AfterAll
    static void stop() {
        JWKS.close();
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MutableClock clock;

    @Autowired
    private LocationService locations;

    @Autowired
    private StaleDriverSweeper sweeper;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private StringRedisTemplate redis;

    private HttpTestClient http;
    private UUID driver;
    private String driverToken;
    private String riderToken;

    @BeforeEach
    void setUp() {
        clock.set(Instant.now());
        http = new HttpTestClient(port);
        driver = UUID.randomUUID();
        driverToken = driverToken(driver, "ECONOMY");
        riderToken = TOKENS.token(UUID.randomUUID(), "RIDER");
        for (MessageListenerContainer container : listeners.getListenerContainers()) {
            ContainerTestUtils.waitForAssignment(container, PARTITIONS);
        }
    }

    private static String driverToken(UUID id, String vehicleType) {
        return TOKENS.token(id, c -> c.claim("roles", List.of("DRIVER")).claim("vehicle_type", vehicleType));
    }

    private Response setAvailability(String token, Object body) {
        return http.put("/api/v1/drivers/me/availability", body, token);
    }

    // ------------------------------------------------------------------ shifts over REST

    @Test
    void driverGoesOnlineIsVisibleToRidersAndGoesOffline() {
        Response online = setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", MG_ROAD));
        assertThat(online.status()).isEqualTo(200);
        assertThat(online.text("status")).isEqualTo("AVAILABLE");
        assertThat(online.text("cityId")).isEqualTo("blr");
        assertThat(online.text("vehicleType")).as("from the token, not the request").isEqualTo("ECONOMY");

        assertThat(http.get("/api/v1/drivers/me/availability", driverToken).text("status")).isEqualTo("AVAILABLE");
        Response nearby = http.get("/api/v1/drivers/nearby?lat=12.9757&lng=77.6067&vehicleType=ECONOMY&radiusMeters=500", riderToken);
        assertThat(nearby.status()).isEqualTo(200);
        assertThat(nearby.text("cityId")).isEqualTo("blr");
        assertThat(nearby.body().path("cars").size()).isGreaterThanOrEqualTo(1);
        assertThat(nearby.raw().body()).doesNotContain(driver.toString());

        Response offline = setAvailability(driverToken, Map.of("status", "OFFLINE"));
        assertThat(offline.text("status")).isEqualTo("OFFLINE");
        assertThat(setAvailability(driverToken, Map.of("status", "OFFLINE")).status()).as("idempotent").isEqualTo(200);
        assertThat(http.get("/api/v1/drivers/me/availability", driverToken).text("status")).isEqualTo("OFFLINE");
    }

    @Test
    void driversCannotGoOfflineDuringATrip() {
        setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", MG_ROAD));
        new DriverStateRedis(redis).confirmOnTrip("blr", driver, UUID.randomUUID(), UUID.randomUUID());

        Response offline = setAvailability(driverToken, Map.of("status", "OFFLINE"));

        assertThat(offline.status()).isEqualTo(409);
        assertThat(offline.text("code")).isEqualTo("DRIVER_ON_TRIP");
        assertThat(http.get("/api/v1/drivers/me/availability", driverToken).text("status")).isEqualTo("ON_TRIP");
    }

    @Test
    void shiftRulesAreEnforced() {
        // Delhi: no service area there
        Response outside = setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", Map.of("lat", 28.6139, "lng", 77.2090)));
        assertThat(outside.status()).isEqualTo(422);
        assertThat(outside.text("code")).isEqualTo("OUTSIDE_SERVICE_AREA");

        Response noLocation = setAvailability(driverToken, Map.of("status", "AVAILABLE"));
        assertThat(noLocation.status()).isEqualTo(400);
        assertThat(noLocation.text("code")).isEqualTo("LOCATION_REQUIRED");

        String noVehicle = TOKENS.token(UUID.randomUUID(), "DRIVER");
        Response unregistered = setAvailability(noVehicle, Map.of("status", "AVAILABLE", "location", MG_ROAD));
        assertThat(unregistered.status()).isEqualTo(403);
        assertThat(unregistered.text("code")).isEqualTo("VEHICLE_NOT_REGISTERED");

        assertThat(setAvailability(riderToken, Map.of("status", "OFFLINE")).status()).isEqualTo(403);
        assertThat(http.get("/api/v1/drivers/nearby?lat=12.97&lng=77.60", driverToken).status()).isEqualTo(403);
        assertThat(http.get("/api/v1/drivers/nearby?lat=12.97&lng=77.60&radiusMeters=99999", riderToken).status()).isEqualTo(400);
    }

    // ------------------------------------------------------------------ ingest through Kafka

    @Test
    void pingsFromKafkaMoveTheDriver() {
        setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", MG_ROAD));
        long lagCountBefore = meters.get("location.ingest.lag").timer().count();

        send(new DriverLocationPing(1, driver, 12.9800, 77.6100, 45.0, 9.0, null, clock.instant().plusMillis(10)));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(locations.currentState(driver).orElseThrow().position().lat()).isEqualTo(12.98));
        assertThat(meters.get("location.ingest.lag").timer().count()).isGreaterThan(lagCountBefore);
    }

    @Test
    void pingsForDriversNotOnShiftAreIgnored() {
        double before = meters.get("location.pings").tag("outcome", "not_online").counter().count();
        send(new DriverLocationPing(1, driver, 12.98, 77.61, null, null, null, clock.instant()));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(meters.get("location.pings").tag("outcome", "not_online").counter().count()).isGreaterThan(before));
        assertThat(locations.currentState(driver)).isEmpty();
    }

    @Test
    void malformedPingsGoToTheDeadLetterTopicAndDoNotBlockTheStream() throws Exception {
        setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", MG_ROAD));
        String marker = "garbage-" + UUID.randomUUID();
        kafka.send(Topics.DRIVER_LOCATION, driver.toString(), "{not json " + marker).get();
        send(new DriverLocationPing(1, driver, 12.9810, 77.6110, null, null, null, clock.instant().plusMillis(20)));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(locations.currentState(driver).orElseThrow().position().lat()).isEqualTo(12.981));
        assertThat(recordValues(Topics.deadLetterOf(Topics.DRIVER_LOCATION), null)).anyMatch(v -> v.contains(marker));
    }

    @Test
    void anOnTripDriversPingsReachTheirRiderAsDriverLocation() {
        setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", MG_ROAD));
        UUID rider = UUID.randomUUID();
        UUID trip = UUID.randomUUID();
        new DriverStateRedis(redis).confirmOnTrip("blr", driver, trip, rider);

        Instant at = clock.instant().plusMillis(30);
        send(new DriverLocationPing(1, driver, 12.9820, 77.6120, 180.0, 7.5, null, at));

        List<String> pushed = recordValues(Topics.NOTIFICATIONS, rider.toString());
        assertThat(pushed).hasSize(1);
        JsonNode notification = JSON.readTree(pushed.getFirst());
        assertThat(notification.path("userId").asString()).isEqualTo(rider.toString());
        JsonNode message = notification.path("message");
        assertThat(message.path("type").asString()).isEqualTo("DRIVER_LOCATION");
        assertThat(message.path("tripId").asString()).isEqualTo(trip.toString());
        assertThat(message.path("driverId").asString()).isEqualTo(driver.toString());
        assertThat(message.path("lat").asDouble()).isEqualTo(12.982);
        assertThat(message.path("lng").asDouble()).isEqualTo(77.612);
        assertThat(message.path("heading").asDouble()).isEqualTo(180.0);
        assertThat(message.path("at").asString()).isEqualTo(at.toString());
    }

    // ------------------------------------------------------------------ operations

    @Test
    void operatorsSeeEveryOnShiftDriverWithExactPositions() {
        setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", Map.of("lat", 12.975649, "lng", 77.606651)));
        String operator = TOKENS.token(UUID.randomUUID(), "OPERATOR");
        clock.advance(Duration.ofSeconds(2));   // past any snapshot cached by an earlier test

        Response r = http.get("/api/v1/ops/drivers?city=blr", operator);

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.text("cityId")).isEqualTo("blr");
        JsonNode mine = null;
        for (JsonNode d : r.body().path("drivers")) {
            if (d.path("id").asString().equals(driver.toString())) {
                mine = d;
            }
        }
        assertThat(mine).as("listed").isNotNull();
        assertThat(mine.path("status").asString()).isEqualTo("AVAILABLE");
        assertThat(mine.path("vehicleType").asString()).isEqualTo("ECONOMY");
        assertThat(mine.path("lat").asDouble()).as("not rounded").isEqualTo(12.975649);
        assertThat(r.body().path("counts").path("AVAILABLE").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(r.body().path("truncated").asBoolean()).isFalse();

        assertThat(http.get("/api/v1/ops/drivers?city=blr", riderToken).status()).isEqualTo(403);
        assertThat(http.get("/api/v1/ops/drivers?city=blr", driverToken).status()).isEqualTo(403);
        assertThat(http.get("/api/v1/ops/drivers?city=pune", operator).text("code")).isEqualTo("UNKNOWN_CITY");
        assertThat(http.get("/api/v1/ops/drivers?city=BLR*", operator).status()).isEqualTo(400);
    }

    // ------------------------------------------------------------------ stale sweeping

    @Test
    void silentDriversAreHiddenAndComeBackWhenPingsResume() {
        setAvailability(driverToken, Map.of("status", "AVAILABLE", "location", MG_ROAD));

        clock.advance(Duration.ofSeconds(21));
        sweeper.sweep();

        assertThat(locations.currentState(driver).orElseThrow().status()).isEqualTo(DriverStatus.STALE);
        assertThat(http.get("/api/v1/drivers/me/availability", driverToken).text("status")).isEqualTo("STALE");

        send(new DriverLocationPing(1, driver, 12.9756, 77.6066, null, null, null, clock.instant()));
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(locations.currentState(driver).orElseThrow().status()).isEqualTo(DriverStatus.AVAILABLE));
    }

    @Test
    void operationalEndpointsArePublicAndExposeTheLocationMetrics() {
        assertThat(http.get("/actuator/health", null).status()).isEqualTo(200);
        String metrics = http.get("/actuator/prometheus", null).raw().body();
        assertThat(metrics).contains("location_ingest_lag_seconds_bucket").contains("location_drivers_available");
    }

    // ------------------------------------------------------------------ helpers

    private void send(DriverLocationPing ping) {
        try {
            kafka.send(Topics.DRIVER_LOCATION, ping.driverId().toString(), JSON.writeValueAsString(ping)).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Values on {@code topic} (only those with {@code key}, if given), read from the beginning for up to 10 s. */
    private List<String> recordValues(String topic, @Nullable String key) {
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "reader-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            List<String> values = new java.util.ArrayList<>();
            long deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline && values.isEmpty()) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                    if (key == null || key.equals(r.key())) {
                        values.add(r.value());
                    }
                }
            }
            return values;
        }
    }
}
