package com.ridedispatch.trip;

import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.common.test.KafkaContainerConfig;
import com.ridedispatch.common.test.MutableClock;
import com.ridedispatch.common.test.PostgresContainerConfig;
import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.quote.Quote;
import com.ridedispatch.quote.QuoteCodec;
import com.ridedispatch.quote.QuoteKeys;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.json.JsonMapper;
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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rd.trips.purge.enabled=false",
        "rd.quotes.active-key-id=test-1",
        "rd.quotes.keys.test-1=" + AbstractTripServiceIntegrationTest.QUOTE_KEY_B64})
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

        @Bean
        NewTopic paymentEvents() {
            return new NewTopic(Topics.PAYMENT_EVENTS, 3, (short) 1);
        }

        @Bean
        NewTopic paymentEventsDlt() {
            return new NewTopic(Topics.deadLetterOf(Topics.PAYMENT_EVENTS), 3, (short) 1);
        }
    }

    /** Shared by every test class in the context; lives for the whole test JVM. */
    static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);

    static final String QUOTE_KEY_B64 = "dHJpcC1zZXJ2aWNlLXRlc3QtcXVvdGUta2V5LTMyLWJ5dGVzIQ==";
    static final QuoteCodec QUOTES = new QuoteCodec(QuoteKeys.fromBase64("test-1", Map.of("test-1", QUOTE_KEY_B64)));
    static final String PICKUP_CELL = "8861892593fffff";
    static final Map<VehicleType, FareCard> FARE_CARDS = Map.of(
            VehicleType.ECONOMY, card("40.00", "12.00", "60.00"),
            VehicleType.PREMIUM, card("80.00", "20.00", "120.00"),
            VehicleType.XL, card("100.00", "25.00", "150.00"));

    private final Map<String, Quote> quotesByRequest = new ConcurrentHashMap<>();

    static FareCard card(String base, String perKm, String minimum) {
        return new FareCard(Money.of(base, "INR"), Money.of(perKm, "INR"), Money.of(minimum, "INR"), new BigDecimal("1.35"));
    }

    // Bengaluru: MG Road -> Koramangala (~4.9 km straight line). Mumbai is another city: a Bengaluru -> Mumbai trip
    // is outside any single service area.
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

    /**
     * Requests a ride the way a client does: with a quote "from pricing-service" (signed here with the test key). Like
     * a real client, a retry with the same Idempotency-Key and inputs resends the same quote while it is valid.
     */
    Response requestRide(String token, String key, Map<String, Object> pickup, Map<String, Object> dropoff, String type) {
        UUID riderId = token == null ? UUID.randomUUID() : subjectOf(token);
        String request = riderId + "|" + key + "|" + pickup + "|" + dropoff + "|" + type;
        Quote quote = quotesByRequest.compute(request, (k, cached) -> cached != null && !cached.isExpiredAt(clock.instant())
                ? cached : quote(riderId, point(pickup), point(dropoff), VehicleType.valueOf(type), BigDecimal.ONE));
        return requestRideWithQuote(token, key, QUOTES.sign(quote));
    }

    Response requestRideWithQuote(String token, String key, String quoteToken) {
        return http.post("/api/v1/rides", Map.of("quote", quoteToken), token, Map.of("Idempotency-Key", key));
    }

    /** A quote as pricing-service would issue it now, with Bengaluru's rate cards. */
    Quote quote(UUID riderId, GeoPoint pickup, GeoPoint dropoff, VehicleType type, BigDecimal surge) {
        FareCard card = FARE_CARDS.get(type);
        Instant now = clock.instant();
        return new Quote(UUID.randomUUID(), riderId, "blr", type, pickup, dropoff, PICKUP_CELL, card, surge,
                card.fare(pickup.distanceMetersTo(dropoff), surge), now, now.plus(Duration.ofMinutes(2)));
    }

    static GeoPoint point(Map<String, Object> location) {
        return GeoPoint.of(((Number) location.get("lat")).doubleValue(), ((Number) location.get("lng")).doubleValue());
    }

    static UUID subjectOf(String jwt) {
        String payload = new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
        return UUID.fromString(JsonMapper.builder().build().readTree(payload).path("sub").asString());
    }

    UUID newRide() {
        return UUID.fromString(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));
    }
}
