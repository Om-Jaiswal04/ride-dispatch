package com.ridedispatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.common.test.MutableClock;
import com.ridedispatch.common.test.RedisContainerConfig;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.quote.Quote;
import com.ridedispatch.quote.QuoteCodec;
import com.ridedispatch.quote.QuoteKeys;
import com.uber.h3core.H3Core;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rd.pricing.surge.enabled=false",
        "rd.quotes.active-key-id=test-1",
        "rd.quotes.keys.test-1=" + PricingServiceIntegrationTest.KEY_B64})
@Import({RedisContainerConfig.class, PricingServiceIntegrationTest.TestBeans.class})
class PricingServiceIntegrationTest {

    static final String KEY_B64 = "cHJpY2luZy1pbnRlZ3JhdGlvbi10ZXN0LWtleS0zMmJ5dGVzIQ==";
    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final QuoteCodec VERIFIER = new QuoteCodec(QuoteKeys.fromBase64("test-1", Map.of("test-1", KEY_B64)));
    private static final Map<String, Object> MG_ROAD = Map.of("lat", 12.9756, "lng", 77.6066);
    private static final Map<String, Object> KORAMANGALA = Map.of("lat", 12.9352, "lng", 77.6245);

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        @Primary
        MutableClock testClock() {
            return MutableClock.startingNow();
        }
    }

    @DynamicPropertySource
    static void jwks(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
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
    MutableClock clock;

    @Autowired
    H3Core h3;

    HttpTestClient http;
    UUID rider;
    String riderToken;

    @BeforeEach
    void setUp() {
        redis.execute(c -> {
            c.serverCommands().flushAll();
            return null;
        }, true);
        clock.set(Instant.now());
        http = new HttpTestClient(port);
        rider = UUID.randomUUID();
        riderToken = TOKENS.token(rider, "RIDER");
    }

    private Response quote(Map<String, Object> pickup, Map<String, Object> dropoff, String type, String token) {
        return http.post("/api/v1/quotes", Map.of("pickup", pickup, "dropoff", dropoff, "vehicleType", type), token);
    }

    @Test
    void aQuoteIsSignedAndCarriesEverythingTheTripNeeds() {
        Response r = quote(MG_ROAD, KORAMANGALA, "ECONOMY", riderToken);

        assertThat(r.status()).isEqualTo(200);
        Quote q = VERIFIER.verify(r.text("quote"));
        assertThat(q.quoteId().toString()).isEqualTo(r.text("quoteId"));
        assertThat(q.riderId()).as("bound to the caller").isEqualTo(rider);
        assertThat(q.cityId()).isEqualTo("blr");
        assertThat(q.vehicleType()).isEqualTo(VehicleType.ECONOMY);
        assertThat(q.pickupCell()).isEqualTo(h3.latLngToCellAddress(12.9756, 77.6066, 8));
        assertThat(q.surgeMultiplier()).isEqualByComparingTo("1.00");
        // 4.9 km straight line x 1.35 = 6.6 road km -> 40 + 12 x 6.6 ~= 119
        double meters = GeoPoint.of(12.9756, 77.6066).distanceMetersTo(GeoPoint.of(12.9352, 77.6245));
        assertThat(q.estimatedFare()).isEqualTo(q.fareCard().fare(meters, BigDecimal.ONE));
        assertThat(r.body().path("fare").path("amount").asString()).isEqualTo(q.estimatedFare().amount().toPlainString());
        assertThat(q.expiresAt()).isEqualTo(q.issuedAt().plus(Duration.ofMinutes(2)));
        assertThat(r.body().path("etaToPickupSeconds").isNull()).as("no driver nearby").isTrue();
    }

    @Test
    void thePublishedSurgeOfThePickupCellIsAppliedAndBounded() {
        String cell = h3.latLngToCellAddress(12.9756, 77.6066, 8);
        redis.opsForValue().set("surge:{blr}:" + cell, "1.6");
        Response surging = quote(MG_ROAD, KORAMANGALA, "ECONOMY", riderToken);
        Quote q = VERIFIER.verify(surging.text("quote"));
        assertThat(q.surgeMultiplier()).isEqualByComparingTo("1.60");
        assertThat(surging.body().path("surgeMultiplier").asDouble()).isEqualTo(1.6);
        Quote flat = VERIFIER.verify(quote(KORAMANGALA, MG_ROAD, "ECONOMY", riderToken).text("quote"));
        assertThat(q.estimatedFare().amount()).as("only the surging pickup cell")
                .isEqualByComparingTo(flat.estimatedFare().amount().multiply(new BigDecimal("1.6")).setScale(2, java.math.RoundingMode.HALF_EVEN));

        redis.opsForValue().set("surge:{blr}:" + cell, "9.99");
        assertThat(VERIFIER.verify(quote(MG_ROAD, KORAMANGALA, "ECONOMY", riderToken).text("quote")).surgeMultiplier())
                .as("capped").isEqualByComparingTo("3.00");
        redis.opsForValue().set("surge:{blr}:" + cell, "garbage");
        assertThat(VERIFIER.verify(quote(MG_ROAD, KORAMANGALA, "ECONOMY", riderToken).text("quote")).surgeMultiplier())
                .as("unreadable = no surge").isEqualByComparingTo("1.00");
    }

    @Test
    void theEtaComesFromTheNearestAvailableDriverOfThatType() {
        DriverStateRedis drivers = new DriverStateRedis(redis);
        drivers.goOnline("blr", UUID.randomUUID(), VehicleType.ECONOMY, GeoPoint.of(12.9846, 77.6066), clock.instant(),
                Duration.ofHours(1));   // ~1 km north of the pickup

        Response economy = quote(MG_ROAD, KORAMANGALA, "ECONOMY", riderToken);
        assertThat(economy.body().path("etaToPickupSeconds").asInt()).as("1 km x 1.35 / 6 m/s").isBetween(220, 230);
        assertThat(quote(MG_ROAD, KORAMANGALA, "XL", riderToken).body().path("etaToPickupSeconds").isNull()).isTrue();
    }

    @Test
    void invalidTripsAndCallersAreRefused() {
        Map<String, Object> mumbai = Map.of("lat", 19.0760, "lng", 72.8777);   // a served city, but not the pickup's
        assertThat(quote(MG_ROAD, mumbai, "ECONOMY", riderToken).text("code")).isEqualTo("OUTSIDE_SERVICE_AREA");
        assertThat(quote(MG_ROAD, Map.of("lat", 12.9757, "lng", 77.6067), "ECONOMY", riderToken).text("code")).isEqualTo("TRIP_TOO_SHORT");
        assertThat(quote(MG_ROAD, KORAMANGALA, "BICYCLE", riderToken).status()).isEqualTo(400);
        assertThat(quote(Map.of("lat", 91, "lng", 77.6), KORAMANGALA, "ECONOMY", riderToken).status()).isEqualTo(400);
        assertThat(quote(MG_ROAD, KORAMANGALA, "ECONOMY", TOKENS.token(UUID.randomUUID(), "DRIVER")).status()).isEqualTo(403);
        assertThat(quote(MG_ROAD, KORAMANGALA, "ECONOMY", null).status()).isEqualTo(401);
    }
}
