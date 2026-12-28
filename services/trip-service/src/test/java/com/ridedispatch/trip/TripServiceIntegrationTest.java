package com.ridedispatch.trip;

import static com.ridedispatch.common.test.HttpTestClient.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.trip.application.ActiveTripConflictException;
import com.ridedispatch.trip.application.ConcurrentTripModificationException;
import com.ridedispatch.trip.application.RideService;
import com.ridedispatch.trip.application.TripRepository;
import com.ridedispatch.trip.domain.Trip;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

class TripServiceIntegrationTest extends AbstractTripServiceIntegrationTest {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TripRepository trips;

    @Autowired
    private RideService rides;

    @Autowired
    private TransactionTemplate tx;

    // ------------------------------------------------------------------ request

    @Test
    void requestingARideReturns202WithAnEstimateAndRecordsEverything() {
        Response r = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY");

        assertThat(r.status()).isEqualTo(202);
        String id = r.text("id");
        assertThat(r.header("Location")).isEqualTo("/api/v1/rides/" + id);
        assertThat(r.header("Idempotent-Replayed")).isNull();
        assertThat(r.text("status")).isEqualTo("SEARCHING");
        assertThat(r.text("riderId")).isEqualTo(rider.toString());
        assertThat(r.text("cityId")).isEqualTo("blr");
        assertThat(r.body().has("driverId")).isFalse();
        assertThat(r.text("surgeMultiplier")).isEqualTo("1.00");

        double meters = GeoPoint.of(12.9756, 77.6066).distanceMetersTo(GeoPoint.of(12.9352, 77.6245));
        Money expected = FARE_CARDS.get(VehicleType.ECONOMY).fare(meters, new BigDecimal("1.00"));
        assertThat(r.body().path("estimatedFare").path("amount").asString()).isEqualTo(expected.amount().toPlainString());
        assertThat(r.body().path("estimatedFare").path("currency").asString()).isEqualTo("INR");

        UUID tripId = UUID.fromString(id);
        assertThat(count("SELECT count(*) FROM trip_transitions WHERE trip_id = :id AND to_status = 'SEARCHING'", tripId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM idempotency_keys WHERE trip_id = :id", tripId)).isEqualTo(1);
    }

    @Test
    void retryWithTheSameKeyReplaysTheOriginalRide() {
        String key = "key-" + UUID.randomUUID();
        Response first = requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "ECONOMY");
        Response retry = requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "ECONOMY");

        assertThat(retry.status()).isEqualTo(202);
        assertThat(retry.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(retry.text("id")).isEqualTo(first.text("id"));
        assertThat(ridesOf(rider)).isEqualTo(1);
    }

    @Test
    void reusingAKeyForADifferentRequestIsRejected() {
        String key = "key-" + UUID.randomUUID();
        requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "ECONOMY");

        Response r = requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "PREMIUM");

        assertThat(r.status()).isEqualTo(422);
        assertThat(r.text("code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void idempotencyKeysAreScopedPerRider() {
        String key = "shared-key-" + UUID.randomUUID();
        Response mine = requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "ECONOMY");
        Response theirs = requestRide(TOKENS.token(UUID.randomUUID(), "RIDER"), key, MG_ROAD, KORAMANGALA, "ECONOMY");

        assertThat(theirs.status()).isEqualTo(202);
        assertThat(theirs.header("Idempotent-Replayed")).isNull();
        assertThat(theirs.text("id")).isNotEqualTo(mine.text("id"));
    }

    @Test
    void aRiderCannotHaveTwoActiveRides() {
        String firstId = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id");

        Response second = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, INDIRANAGAR, "ECONOMY");

        assertThat(second.status()).isEqualTo(409);
        assertThat(second.text("code")).isEqualTo("RIDE_ALREADY_ACTIVE");
        assertThat(second.text("activeRideId")).isEqualTo(firstId);
    }

    @Test
    void concurrentRequestsWithDifferentKeysCreateExactlyOneRide() throws Exception {
        List<Response> results = runConcurrently(10,
                i -> requestRide(riderToken, "key-" + i + "-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY"));

        assertThat(results).filteredOn(r -> r.status() == 202).hasSize(1);
        assertThat(results).filteredOn(r -> r.status() != 202)
                .allSatisfy(r -> assertThat(r.text("code")).isEqualTo("RIDE_ALREADY_ACTIVE"));
        assertThat(ridesOf(rider)).isEqualTo(1);
    }

    @Test
    void concurrentRetriesWithOneKeyAllGetTheSameRide() throws Exception {
        String key = "key-" + UUID.randomUUID();
        List<Response> results = runConcurrently(10, i -> requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "ECONOMY"));

        assertThat(results).allSatisfy(r -> assertThat(r.status()).isEqualTo(202));
        assertThat(results.stream().map(r -> r.text("id")).distinct()).hasSize(1);
        assertThat(results).filteredOn(r -> r.header("Idempotent-Replayed") == null).hasSize(1);
        assertThat(ridesOf(rider)).isEqualTo(1);
    }

    @Test
    void businessRulesAreEnforced() {
        Response outside = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, MUMBAI, "ECONOMY");
        assertThat(outside.status()).isEqualTo(422);
        assertThat(outside.text("code")).isEqualTo("OUTSIDE_SERVICE_AREA");

        Response tooShort = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD,
                Map.of("lat", 12.9757, "lng", 77.6067), "ECONOMY");
        assertThat(tooShort.status()).isEqualTo(422);
        assertThat(tooShort.text("code")).isEqualTo("TRIP_TOO_SHORT");
        assertThat(ridesOf(rider)).isZero();
    }

    @Test
    void malformedRequestsAreRejected() {
        Response invalid = http.post("/api/v1/rides", Map.of("pickup", MG_ROAD, "dropoff", KORAMANGALA, "vehicleType", "ECONOMY"),
                riderToken, Map.of("Idempotency-Key", "key-" + UUID.randomUUID()));
        assertThat(invalid.status()).as("coordinates alone are no longer accepted: a quote is required").isEqualTo(400);
        assertThat(invalid.text("code")).isEqualTo("VALIDATION_FAILED");
        List<String> fields = new ArrayList<>();
        invalid.body().path("errors").forEach(e -> fields.add(e.path("field").asString()));
        assertThat(fields).containsExactly("quote");

        Response noKey = http.post("/api/v1/rides",
                Map.of("quote", QUOTES.sign(quote(rider, point(MG_ROAD), point(KORAMANGALA), VehicleType.ECONOMY, BigDecimal.ONE))),
                riderToken);
        assertThat(noKey.status()).isEqualTo(400);

        Response badKey = requestRide(riderToken, "short", MG_ROAD, KORAMANGALA, "ECONOMY");
        assertThat(badKey.status()).isEqualTo(400);
        assertThat(badKey.text("code")).isEqualTo("INVALID_IDEMPOTENCY_KEY");
    }

    @Test
    void onlyAuthenticatedRidersCanRequest() {
        assertThat(requestRide(null, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").status()).isEqualTo(401);
        Response asDriver = requestRide(TOKENS.token(UUID.randomUUID(), "DRIVER"), "key-" + UUID.randomUUID(),
                MG_ROAD, KORAMANGALA, "ECONOMY");
        assertThat(asDriver.status()).isEqualTo(403);
        assertThat(asDriver.text("code")).isEqualTo("FORBIDDEN");
    }

    // ------------------------------------------------------------------ read

    @Test
    void ridesAreVisibleOnlyToTheirRiderAndAssignedDriver() {
        UUID tripId = UUID.fromString(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));
        UUID driver = UUID.randomUUID();

        assertThat(http.get("/api/v1/rides/" + tripId, riderToken).status()).isEqualTo(200);
        Response stranger = http.get("/api/v1/rides/" + tripId, TOKENS.token(UUID.randomUUID(), "RIDER"));
        assertThat(stranger.status()).isEqualTo(404);
        assertThat(stranger.text("code")).isEqualTo("RIDE_NOT_FOUND");
        assertThat(http.get("/api/v1/rides/" + UUID.randomUUID(), riderToken).status()).isEqualTo(404);
        assertThat(http.get("/api/v1/rides/" + tripId, TOKENS.token(driver, "DRIVER")).status()).isEqualTo(404);

        assign(tripId, driver);

        Response asDriver = http.get("/api/v1/rides/" + tripId, TOKENS.token(driver, "DRIVER"));
        assertThat(asDriver.status()).isEqualTo(200);
        assertThat(asDriver.text("status")).isEqualTo("DRIVER_ASSIGNED");
        assertThat(asDriver.text("driverId")).isEqualTo(driver.toString());
    }

    // ------------------------------------------------------------------ cancel

    @Test
    void cancellingIsIdempotentAndFreesTheRiderForANewRide() {
        String id = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id");

        Response cancelled = http.post("/api/v1/rides/" + id + "/cancel", Map.of("reason", "plans changed"), riderToken);
        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.text("status")).isEqualTo("CANCELLED");
        assertThat(cancelled.text("cancelledBy")).isEqualTo("RIDER");
        assertThat(cancelled.text("cancelReason")).isEqualTo("plans changed");

        Response again = http.post("/api/v1/rides/" + id + "/cancel", null, riderToken);
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.text("cancelledAt")).isEqualTo(cancelled.text("cancelledAt"));
        assertThat(count("SELECT count(*) FROM trip_transitions WHERE trip_id = :id AND to_status = 'CANCELLED'", UUID.fromString(id)))
                .as("a repeated cancel records nothing new").isEqualTo(1);

        assertThat(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").status()).isEqualTo(202);
    }

    @Test
    void cancellationRulesAreEnforced() {
        String id = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id");
        assertThat(http.post("/api/v1/rides/" + id + "/cancel", null, TOKENS.token(UUID.randomUUID(), "RIDER")).status())
                .as("someone else's ride").isEqualTo(404);

        UUID tripId = UUID.fromString(id);
        UUID driver = UUID.randomUUID();
        assign(tripId, driver);
        inTx(() -> {
            Trip trip = trips.findById(tripId).orElseThrow();
            trip.markDriverArrived(driver, clock.instant());
            trip.start(driver, "1234", clock.instant());
            trip.complete(driver, GeoPoint.of(12.9352, 77.6245), Money.of("150.00", "INR"), clock.instant());
            trips.update(trip);
        });

        Response tooLate = http.post("/api/v1/rides/" + id + "/cancel", null, riderToken);
        assertThat(tooLate.status()).isEqualTo(409);
        assertThat(tooLate.text("code")).isEqualTo("INVALID_STATE_TRANSITION");
        assertThat(tooLate.text("currentStatus")).isEqualTo("COMPLETED");
    }

    // ------------------------------------------------------------------ history

    @Test
    void historyIsPaginatedNewestFirstWithOpaqueCursors() {
        List<String> created = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String id = requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id");
            http.post("/api/v1/rides/" + id + "/cancel", null, riderToken);
            created.addFirst(id);
            clock.advance(Duration.ofMillis(2));   // distinct UUIDv7 milliseconds => strict creation order
        }

        List<String> seen = new ArrayList<>();
        List<Integer> pageSizes = new ArrayList<>();
        String cursor = null;
        do {
            Response page = http.get("/api/v1/riders/me/rides?limit=2" + (cursor == null ? "" : "&cursor=" + cursor), riderToken);
            assertThat(page.status()).isEqualTo(200);
            pageSizes.add(page.body().path("items").size());
            page.body().path("items").forEach(item -> seen.add(item.path("id").asString()));
            cursor = page.body().has("nextCursor") ? page.text("nextCursor") : null;
        } while (cursor != null);

        assertThat(pageSizes).containsExactly(2, 2, 1);
        assertThat(seen).containsExactlyElementsOf(created);
    }

    @Test
    void historyRejectsInvalidPagingInput() {
        assertThat(http.get("/api/v1/riders/me/rides?cursor=garbage", riderToken).text("code")).isEqualTo("INVALID_CURSOR");
        assertThat(http.get("/api/v1/riders/me/rides?limit=0", riderToken).status()).isEqualTo(400);
        assertThat(http.get("/api/v1/riders/me/rides?limit=101", riderToken).status()).isEqualTo(400);
        assertThat(http.get("/api/v1/riders/me/rides", riderToken).body().path("items").size()).isZero();
    }

    // ------------------------------------------------------------------ database backstops

    @Test
    void theDatabaseItselfRejectsASecondActiveRideForARider() {
        UUID tripId = UUID.fromString(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO trips (id, rider_id, city_id, vehicle_type, status, pickup_lat, pickup_lng, dropoff_lat,
                    dropoff_lng, currency, estimated_fare, surge_multiplier, requested_at, version, updated_at,
                    fare_base, fare_per_km, fare_minimum, road_factor)
                SELECT gen_random_uuid(), rider_id, city_id, vehicle_type, 'SEARCHING', pickup_lat, pickup_lng,
                    dropoff_lat, dropoff_lng, currency, estimated_fare, surge_multiplier, now(), 0, now(),
                    fare_base, fare_per_km, fare_minimum, road_factor
                FROM trips WHERE id = :id""").param("id", tripId).update())
                .isInstanceOf(DuplicateKeyException.class).hasMessageContaining("ux_trips_active_rider");
    }

    @Test
    void theDatabaseRejectsADriverOnASearchingTrip() {
        UUID tripId = UUID.fromString(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));
        assertThatThrownBy(() -> jdbc.sql("UPDATE trips SET driver_id = gen_random_uuid() WHERE id = :id").param("id", tripId).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("ck_trips_driver_matches_status");
    }

    @Test
    void aDriverCanNeverBeAssignedToTwoActiveTrips() {
        UUID driver = UUID.randomUUID();
        UUID first = UUID.fromString(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));
        UUID otherRider = UUID.randomUUID();
        UUID second = UUID.fromString(requestRide(TOKENS.token(otherRider, "RIDER"), "key-" + UUID.randomUUID(),
                MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));

        assign(first, driver);

        assertThatThrownBy(() -> assign(second, driver))
                .isInstanceOf(ActiveTripConflictException.class)
                .extracting(e -> ((ActiveTripConflictException) e).party()).isEqualTo(ActiveTripConflictException.Party.DRIVER);
        assertThat(trips.findById(second).orElseThrow().driverId()).isNull();
    }

    @Test
    void staleWritesAreRejectedByOptimisticLocking() {
        UUID tripId = UUID.fromString(requestRide(riderToken, "key-" + UUID.randomUUID(), MG_ROAD, KORAMANGALA, "ECONOMY").text("id"));
        Trip copyA = trips.findById(tripId).orElseThrow();
        Trip copyB = trips.findById(tripId).orElseThrow();

        copyA.cancelByRider(rider, "first writer", null, clock.instant());
        inTx(() -> trips.update(copyA));

        copyB.assignDriver(UUID.randomUUID(), "1234", clock.instant());
        assertThatThrownBy(() -> inTx(() -> trips.update(copyB))).isInstanceOf(ConcurrentTripModificationException.class);
        assertThat(trips.findById(tripId).orElseThrow().snapshot().cancelReason()).isEqualTo("first writer");
    }

    @Test
    void expiredIdempotencyKeysArePurgedAndThenNoLongerReplay() {
        String key = "key-" + UUID.randomUUID();
        String first = requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "ECONOMY").text("id");
        http.post("/api/v1/rides/" + first + "/cancel", null, riderToken);

        clock.advance(Duration.ofHours(25));
        assertThat(rides.purgeExpiredIdempotencyKeys()).isGreaterThanOrEqualTo(1);

        Response afterTtl = requestRide(riderToken, key, MG_ROAD, KORAMANGALA, "ECONOMY");
        assertThat(afterTtl.status()).isEqualTo(202);
        assertThat(afterTtl.text("id")).isNotEqualTo(first);
    }

    @Test
    void operationalEndpointsArePublic() {
        assertThat(http.get("/actuator/health", null).status()).isEqualTo(200);
        assertThat(http.get("/actuator/health/liveness", null).status()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ helpers

    private void assign(UUID tripId, UUID driver) {
        inTx(() -> {
            Trip trip = trips.findById(tripId).orElseThrow();
            trip.assignDriver(driver, "1234", clock.instant());
            trips.update(trip);
        });
    }

    private void inTx(Runnable action) {
        tx.executeWithoutResult(status -> action.run());
    }

    private long ridesOf(UUID riderId) {
        return count("SELECT count(*) FROM trips WHERE rider_id = :id", riderId);
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }
}
