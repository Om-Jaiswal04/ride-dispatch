package com.ridedispatch.trip;

import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.common.test.KafkaContainerConfig;
import com.ridedispatch.common.test.MutableClock;
import com.ridedispatch.common.test.PostgresContainerConfig;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Shared setup so every trip-service integration test runs in one cached context (one Postgres, one Kafka). */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "rd.trips.purge.enabled=false")
@Import({PostgresContainerConfig.class, KafkaContainerConfig.class, AbstractTripServiceIntegrationTest.TestBeans.class})
abstract class AbstractTripServiceIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        @Primary
        MutableClock testClock() {
            return MutableClock.startingNow();
        }

        @Bean
        NewTopic tripEvents() {
            return new NewTopic(Topics.TRIP_EVENTS, 3, (short) 1);
        }
    }

    /** Shared by every test class in the context; lives for the whole test JVM. */
    static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);

    // Bengaluru: MG Road -> Koramangala (~4.9 km straight line); Mumbai is outside the service area.
    static final Map<String, Object> MG_ROAD = Map.of("lat", 12.9756, "lng", 77.6066);
    static final Map<String, Object> KORAMANGALA = Map.of("lat", 12.9352, "lng", 77.6245);
    static final Map<String, Object> INDIRANAGAR = Map.of("lat", 12.9784, "lng", 77.6408);
    static final Map<String, Object> MUMBAI = Map.of("lat", 19.0760, "lng", 72.8777);

    @DynamicPropertySource
    static void jwks(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @LocalServerPort
    int port;

    @Autowired
    MutableClock clock;

    HttpTestClient http;
    UUID rider;
    String riderToken;

    @BeforeEach
    void setUpBase() {
        clock.set(Instant.now());
        http = new HttpTestClient(port);
        rider = UUID.randomUUID();
        riderToken = TOKENS.token(rider, "RIDER");
    }

    Response requestRide(String token, String key, Map<String, Object> pickup, Map<String, Object> dropoff, String type) {
        return http.post("/api/v1/rides", rideBody(pickup, dropoff, type), token, Map.of("Idempotency-Key", key));
    }

    static Map<String, Object> rideBody(Map<String, Object> pickup, Map<String, Object> dropoff, String type) {
        return Map.of("pickup", pickup, "dropoff", dropoff, "vehicleType", type);
    }

    UUID newRide() {
        return UUID.fromString(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));
    }
}
