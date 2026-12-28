package com.ridedispatch.trip;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.quote.Quote;
import com.ridedispatch.quote.QuoteCodec;
import com.ridedispatch.quote.QuoteKeys;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaAdmin;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Phase 5: rides are requested with signed quotes, verified locally (ADR-0012). */
class QuoteRequestIntegrationTest extends AbstractTripServiceIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    KafkaAdmin kafkaAdmin;

    private Quote economyQuote() {
        return quote(rider, point(MG_ROAD), point(KORAMANGALA), VehicleType.ECONOMY, BigDecimal.ONE);
    }

    private String key() {
        return "key-" + UUID.randomUUID();
    }

    @Test
    void theTripIsCreatedFromTheQuoteAndKeepsItsPriceAndRates() {
        FareCard promo = card("30.00", "10.00", "50.00");
        Quote q = quote(rider, point(MG_ROAD), point(KORAMANGALA), VehicleType.PREMIUM, new BigDecimal("1.40"));
        q = new Quote(q.quoteId(), q.riderId(), q.cityId(), q.vehicleType(), q.pickup(), q.dropoff(), q.pickupCell(), promo,
                q.surgeMultiplier(), promo.fare(q.pickup().distanceMetersTo(q.dropoff()), q.surgeMultiplier()), q.issuedAt(), q.expiresAt());

        Response r = requestRideWithQuote(riderToken, key(), QUOTES.sign(q));

        assertThat(r.status()).isEqualTo(202);
        assertThat(r.text("vehicleType")).isEqualTo("PREMIUM");
        assertThat(r.text("surgeMultiplier")).isEqualTo("1.40");
        assertThat(r.body().path("estimatedFare").path("amount").asString()).isEqualTo(q.estimatedFare().amount().toPlainString());
        assertThat(r.text("quoteId")).isEqualTo(q.quoteId().toString());
        UUID trip = UUID.fromString(r.text("id"));
        Map<String, Object> row = jdbc.sql("SELECT pickup_h3, fare_base, fare_per_km, fare_minimum, road_factor FROM trips WHERE id = ?")
                .param(trip).query().singleRow();
        assertThat(row.get("pickup_h3")).isEqualTo(PICKUP_CELL);
        assertThat((BigDecimal) row.get("fare_base")).isEqualByComparingTo("30.00");
        assertThat((BigDecimal) row.get("fare_per_km")).isEqualByComparingTo("10.00");
        assertThat((BigDecimal) row.get("road_factor")).isEqualByComparingTo("1.35");

        JsonNode requested = tripRequestedEvent(trip);
        assertThat(requested.path("pickupCell").asString()).as("demand signal for surge").isEqualTo(PICKUP_CELL);
    }

    @Test
    void theFinalFareUsesTheQuotedRatesAndSurgeNotTodaysRates() {
        FareCard promo = card("30.00", "10.00", "50.00");
        Quote q = quote(rider, point(MG_ROAD), point(KORAMANGALA), VehicleType.ECONOMY, new BigDecimal("1.50"));
        q = new Quote(q.quoteId(), q.riderId(), q.cityId(), q.vehicleType(), q.pickup(), q.dropoff(), q.pickupCell(), promo,
                q.surgeMultiplier(), promo.fare(q.pickup().distanceMetersTo(q.dropoff()), q.surgeMultiplier()), q.issuedAt(), q.expiresAt());
        UUID trip = UUID.fromString(requestRideWithQuote(riderToken, key(), QUOTES.sign(q)).text("id"));
        UUID driver = UUID.randomUUID();
        String driverToken = TOKENS.token(driver, "DRIVER");
        http.post("/internal/v1/trips/" + trip + "/assignment", Map.of("driverId", driver.toString()),
                TOKENS.token(UUID.randomUUID(), "DISPATCHER"));
        http.post("/api/v1/rides/" + trip + "/arrived", null, driverToken);
        String code = http.get("/api/v1/rides/" + trip, riderToken).text("startCode");
        http.post("/api/v1/rides/" + trip + "/start", Map.of("code", code), driverToken);

        Map<String, Object> end = Map.of("lat", 12.9300, "lng", 77.6300);
        Response done = http.post("/api/v1/rides/" + trip + "/complete", Map.of("end", end), driverToken);

        Money expected = promo.fare(point(MG_ROAD).distanceMetersTo(GeoPoint.of(12.93, 77.63)), new BigDecimal("1.50"));
        assertThat(done.body().path("finalFare").path("amount").asString()).isEqualTo(expected.amount().toPlainString());
    }

    @Test
    void tamperedForgedAndBorrowedQuotesAreRejectedAlike() {
        String token = QUOTES.sign(economyQuote());
        String tampered = token.substring(0, 30) + (token.charAt(30) == 'A' ? 'B' : 'A') + token.substring(31);
        QuoteCodec attacker = new QuoteCodec(QuoteKeys.fromBase64("test-1",
                Map.of("test-1", "YXR0YWNrZXItY29udHJvbGxlZC1rZXktb2YtMzItYnl0ZXMh")));
        String forged = attacker.sign(economyQuote());
        String someoneElses = QUOTES.sign(quote(UUID.randomUUID(), point(MG_ROAD), point(KORAMANGALA), VehicleType.ECONOMY, BigDecimal.ONE));

        for (String bad : List.of(tampered, forged, someoneElses, "q1.test-1.not-even.base64")) {
            Response r = requestRideWithQuote(riderToken, key(), bad);
            assertThat(r.status()).isEqualTo(422);
            assertThat(r.text("code")).isEqualTo("INVALID_QUOTE");
        }
        assertThat(jdbc.sql("SELECT count(*) FROM trips WHERE rider_id = ?").param(rider).query(Long.class).single()).isZero();
    }

    @Test
    void anExpiredQuoteIsRefusedButARetryOfTheOriginalRequestStillReplays() {
        String token = QUOTES.sign(economyQuote());
        String key = key();
        Response first = requestRideWithQuote(riderToken, key, token);
        assertThat(first.status()).isEqualTo(202);

        clock.advance(Duration.ofMinutes(3));
        Response retry = requestRideWithQuote(riderToken, key, token);
        assertThat(retry.status()).as("the request succeeded before; the retry must not fail on expiry").isEqualTo(202);
        assertThat(retry.text("id")).isEqualTo(first.text("id"));
        assertThat(retry.header("Idempotent-Replayed")).isEqualTo("true");

        http.post("/api/v1/rides/" + first.text("id") + "/cancel", null, riderToken);
        Response expired = requestRideWithQuote(riderToken, key(), QUOTES.sign(quote(rider, point(MG_ROAD), point(INDIRANAGAR),
                VehicleType.ECONOMY, BigDecimal.ONE)));
        assertThat(expired.status()).as("fresh quote works").isEqualTo(202);
        http.post("/api/v1/rides/" + expired.text("id") + "/cancel", null, riderToken);
        Quote old = economyQuote();
        clock.advance(Duration.ofSeconds(121));
        Response late = requestRideWithQuote(riderToken, key(), QUOTES.sign(old));
        assertThat(late.status()).isEqualTo(422);
        assertThat(late.text("code")).isEqualTo("QUOTE_EXPIRED");
    }

    @Test
    void aQuoteBuysOneRide() {
        String token = QUOTES.sign(economyQuote());
        String id = requestRideWithQuote(riderToken, key(), token).text("id");
        http.post("/api/v1/rides/" + id + "/cancel", null, riderToken);

        Response again = requestRideWithQuote(riderToken, key(), token);

        assertThat(again.status()).isEqualTo(409);
        assertThat(again.text("code")).isEqualTo("QUOTE_ALREADY_USED");
    }

    @Test
    void aQuoteForAnotherAreaIsRefusedEvenWhenValidlySigned() {
        Response r = requestRideWithQuote(riderToken, key(), QUOTES.sign(quote(rider, point(MG_ROAD), point(MUMBAI),
                VehicleType.ECONOMY, BigDecimal.ONE)));
        assertThat(r.text("code")).as("defence in depth").isEqualTo("OUTSIDE_SERVICE_AREA");
    }

    private JsonNode tripRequestedEvent(UUID trip) {
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "quote-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        JsonMapper json = JsonMapper.builder().build();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.TRIP_EVENTS));
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(200))) {
                    JsonNode envelope = json.readTree(r.value());
                    if (trip.toString().equals(r.key()) && envelope.path("eventType").asString().equals("TripRequested")) {
                        return envelope.path("payload");
                    }
                }
            }
        }
        throw new AssertionError("no TripRequested for " + trip);
    }
}
