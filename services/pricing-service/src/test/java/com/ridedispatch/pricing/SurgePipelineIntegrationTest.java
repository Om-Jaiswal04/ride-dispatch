package com.ridedispatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.KafkaContainerConfig;
import com.ridedispatch.common.test.RedisContainerConfig;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.uber.h3core.H3Core;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole surge loop with real Kafka and Redis: supply sampled from the driver index, demand from trip events,
 * Kafka Streams, surge.v1, the Redis writer — and a quote priced with the result.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rd.pricing.surge.interval=1s",
        "rd.pricing.surge.sample-interval=1s",
        "rd.pricing.surge.publish-ttl=10s",
        "rd.pricing.surge.partitions=2",
        "spring.kafka.streams.properties.commit.interval.ms=100",
        "rd.quotes.active-key-id=test-1",
        "rd.quotes.keys.test-1=" + PricingServiceIntegrationTest.KEY_B64})
@Import({RedisContainerConfig.class, KafkaContainerConfig.class, SurgePipelineIntegrationTest.Topics_.class})
class SurgePipelineIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Topics_ {
        @Bean
        NewTopic tripEvents() {
            return new NewTopic(Topics.TRIP_EVENTS, 3, (short) 1);
        }

        @Bean
        NewTopic supply() {
            return new NewTopic(Topics.SURGE_SUPPLY, 2, (short) 1);
        }

        @Bean
        NewTopic surge() {
            return new NewTopic(Topics.SURGE, 2, (short) 1);
        }
    }

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final GeoPoint HOTSPOT = GeoPoint.of(12.9716, 77.5946);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
        registry.add("spring.kafka.streams.application-id", () -> "surge-it-" + UUID.randomUUID());
        registry.add("spring.kafka.streams.state-dir", () -> System.getProperty("java.io.tmpdir") + "/surge-it-" + UUID.randomUUID());
    }

    @AfterAll
    static void stop() {
        JWKS.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    H3Core h3;

    @Test
    void demandAboveSupplyRaisesTheSurgeQuotesArePricedWith() throws Exception {
        String cell = h3.latLngToCellAddress(HOTSPOT.lat(), HOTSPOT.lng(), 8);
        new DriverStateRedis(redis).goOnline("blr", UUID.randomUUID(), VehicleType.ECONOMY, HOTSPOT, Instant.now(), Duration.ofHours(1));

        for (int i = 0; i < 8; i++) {   // 8 requests for 1 driver
            UUID trip = UUID.randomUUID();
            Instant now = Instant.now();
            var payload = new TripEvents.TripRequested(trip, UUID.randomUUID(), "blr", VehicleType.ECONOMY,
                    new TripEvents.Location(HOTSPOT.lat(), HOTSPOT.lng()), new TripEvents.Location(12.93, 77.62), "150.00", "INR", now, cell);
            kafka.send(Topics.TRIP_EVENTS, trip.toString(), JSON.writeValueAsString(EventEnvelope.create(TripEvents.REQUESTED, 1,
                    trip.toString(), "trip-service", payload, Clock.systemUTC()))).get();
        }

        await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofMillis(500)).untilAsserted(() ->
                assertThat(redis.opsForValue().get("surge:{blr}:" + cell)).isNotNull());
        String neighbour = h3.gridDisk(cell, 1).stream().filter(c -> !c.equals(cell)).findFirst().orElseThrow();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(redis.opsForValue().get("surge:{blr}:" + neighbour)).as("spill").isNotNull());
        assertThat(redis.getExpire("surge:{blr}:" + cell)).as("expires on its own if the topology stops").isBetween(1L, 10L);

        String rider = TOKENS.token(UUID.randomUUID(), "RIDER");
        var quote = new HttpTestClient(port).post("/api/v1/quotes", Map.of("pickup", Map.of("lat", HOTSPOT.lat(), "lng", HOTSPOT.lng()),
                "dropoff", Map.of("lat", 12.9352, "lng", 77.6245), "vehicleType", "ECONOMY"), rider);
        assertThat(quote.body().path("surgeMultiplier").asDouble()).isGreaterThan(1.0);
    }
}
