package com.ridedispatch.driverstate;

import static com.ridedispatch.common.test.HttpTestClient.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.test.ContainerImages;
import com.ridedispatch.driverstate.DriverStateRedis.ConfirmResult;
import com.ridedispatch.driverstate.DriverStateRedis.DueOffer;
import com.ridedispatch.driverstate.DriverStateRedis.GoOfflineResult;
import com.ridedispatch.driverstate.DriverStateRedis.OfferOutcome;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Offer and trip scripts against real Redis, including the races that matter. */
@Testcontainers(disabledWithoutDocker = true)
class DriverOffersRedisTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static DriverStateRedis store;

    private static final String CITY = "blr";
    private static final GeoPoint MG_ROAD = GeoPoint.of(12.9756, 77.6066);

    private final Instant t0 = Instant.parse("2026-12-28T10:00:00Z");
    private final Instant fresh = t0.minusSeconds(20);    // positions after this are fresh
    private UUID driver;
    private UUID trip;
    private UUID rider;
    private UUID offer;

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        store = new DriverStateRedis(redis);
    }

    @AfterAll
    static void disconnect() {
        factory.destroy();
    }

    @BeforeEach
    void setUp() {
        redis.execute(c -> {
            c.serverCommands().flushAll();
            return null;
        }, true);
        driver = UUID.randomUUID();
        trip = UUID.randomUUID();
        rider = UUID.randomUUID();
        offer = UUID.randomUUID();
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, Duration.ofHours(12));
    }

    private boolean reserve(UUID d, UUID o) {
        return store.reserve(CITY, d, trip, o, t0.plusSeconds(15), fresh, t0);
    }

    private DriverStatus status(UUID d) {
        return store.state(CITY, d).orElseThrow().status();
    }

    private boolean indexed(UUID d) {
        return store.nearby(CITY, VehicleType.ECONOMY, MG_ROAD, 500, 100).stream().anyMatch(n -> n.driverId().equals(d));
    }

    // ------------------------------------------------------------------ reserve

    @Test
    void reservingTakesTheDriverOutOfMatchingAndCreatesAPendingOffer() {
        assertThat(reserve(driver, offer)).isTrue();

        DriverState s = store.state(CITY, driver).orElseThrow();
        assertThat(s.status()).isEqualTo(DriverStatus.OFFERED);
        assertThat(s.offerId()).isEqualTo(offer);
        assertThat(s.tripId()).isEqualTo(trip);
        assertThat(indexed(driver)).isFalse();
        assertThat(store.offer(CITY, offer)).hasValueSatisfying(o -> {
            assertThat(o.state()).isEqualTo("PENDING");
            assertThat(o.driverId()).isEqualTo(driver);
            assertThat(o.expiresAt()).isEqualTo(t0.plusSeconds(15));
        });
        assertThat(reserve(driver, UUID.randomUUID())).as("a driver holds one offer at a time").isFalse();
    }

    @Test
    void manyDispatchersRacingForOneDriverReserveItExactlyOnce() throws Exception {
        List<Boolean> results = runConcurrently(20, i -> store.reserve(CITY, driver, UUID.randomUUID(), UUID.randomUUID(),
                t0.plusSeconds(15), fresh, t0));
        assertThat(results).filteredOn(r -> r).hasSize(1);
        assertThat(redis.opsForZSet().zCard(DriverKeys.offerExpiry(CITY))).isEqualTo(1);
    }

    @Test
    void driversWithAnOldPositionAreNeverReserved() {
        assertThat(store.reserve(CITY, driver, trip, offer, t0.plusSeconds(15), t0.plusSeconds(1), t0.plusSeconds(21))).isFalse();
        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);
    }

    // ------------------------------------------------------------------ accept / decline / expire

    @Test
    void acceptIsIdempotentAndOnlyForTheOfferedDriver() {
        reserve(driver, offer);

        assertThat(store.accept(CITY, UUID.randomUUID(), offer, t0.plusSeconds(1)).outcome()).isEqualTo(OfferOutcome.NOT_YOURS);
        DriverStateRedis.OfferResult accepted = store.accept(CITY, driver, offer, t0.plusSeconds(2));
        assertThat(accepted.outcome()).isEqualTo(OfferOutcome.OK);
        assertThat(accepted.tripId()).isEqualTo(trip);
        assertThat(store.accept(CITY, driver, offer, t0.plusSeconds(3)).outcome()).as("retry").isEqualTo(OfferOutcome.OK);
        assertThat(store.dueOffers(CITY, t0.plusSeconds(60), 10)).as("no longer expires").isEmpty();
        assertThat(store.accept(CITY, driver, UUID.randomUUID(), t0).outcome()).isEqualTo(OfferOutcome.UNKNOWN);
    }

    @Test
    void acceptAfterTheDeadlineOrAfterGoingOfflineFails() {
        reserve(driver, offer);
        assertThat(store.accept(CITY, driver, offer, t0.plusSeconds(15)).outcome()).as("deadline is exclusive").isEqualTo(OfferOutcome.CLOSED);

        store.goOffline(CITY, driver);
        UUID other = UUID.randomUUID();
        UUID otherOffer = UUID.randomUUID();
        store.goOnline(CITY, other, VehicleType.ECONOMY, MG_ROAD, t0, Duration.ofHours(12));
        reserve(other, otherOffer);
        store.goOffline(CITY, other);
        assertThat(store.accept(CITY, other, otherOffer, t0.plusSeconds(1)).outcome()).isEqualTo(OfferOutcome.DRIVER_GONE);
    }

    @Test
    void declineReturnsTheDriverToMatching() {
        reserve(driver, offer);

        DriverStateRedis.OfferResult declined = store.decline(CITY, driver, offer, fresh);

        assertThat(declined.tripId()).isEqualTo(trip);
        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(store.state(CITY, driver).orElseThrow().offerId()).isNull();
        assertThat(indexed(driver)).isTrue();
        assertThat(store.accept(CITY, driver, offer, t0.plusSeconds(1)).outcome()).isEqualTo(OfferOutcome.CLOSED);
        assertThat(store.decline(CITY, driver, offer, fresh).outcome()).isEqualTo(OfferOutcome.CLOSED);
    }

    @Test
    void aDriverWhoseLastPingIsOldIsReleasedAsStaleNotAvailable() {
        reserve(driver, offer);
        store.decline(CITY, driver, offer, t0.plusSeconds(1));   // cutoff after the last ping
        assertThat(status(driver)).isEqualTo(DriverStatus.STALE);
        assertThat(indexed(driver)).isFalse();
    }

    @Test
    void expiryReleasesTheDriverOnlyOnceAndOnlyWhenDue() {
        reserve(driver, offer);
        DueOffer due = new DueOffer(offer, driver);

        assertThat(store.expire(CITY, due, t0.plusSeconds(14), fresh)).as("not due yet").isEmpty();
        assertThat(store.dueOffers(CITY, t0.plusSeconds(15), 10)).containsExactly(due);
        assertThat(store.expire(CITY, due, t0.plusSeconds(15), fresh)).contains(trip);
        assertThat(store.expire(CITY, due, t0.plusSeconds(16), fresh)).as("idempotent").isEmpty();

        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(indexed(driver)).isTrue();
        assertThat(store.offer(CITY, offer).orElseThrow().state()).isEqualTo("EXPIRED");
    }

    @Test
    void acceptRacingExpiryHasExactlyOneWinner() throws Exception {
        for (int round = 0; round < 50; round++) {
            UUID o = UUID.randomUUID();
            store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, Duration.ofHours(12));
            // Deadline == the instant both sides use: accept treats it as closed only if now >= deadline, so give
            // accept a time just before and expiry a time at the deadline to make both eligible.
            assertThat(store.reserve(CITY, driver, trip, o, t0.plusSeconds(15), fresh, t0)).isTrue();
            List<Object> results = runConcurrently(2, i -> i == 0
                    ? store.accept(CITY, driver, o, t0.plusMillis(14_999)).outcome()
                    : store.expire(CITY, new DueOffer(o, driver), t0.plusSeconds(15), fresh));
            boolean accepted = results.get(0) == OfferOutcome.OK;
            boolean expired = ((Optional<?>) results.get(1)).isPresent();
            assertThat(accepted ^ expired).as("round %d: exactly one of accept/expire wins", round).isTrue();
            assertThat(status(driver)).isEqualTo(accepted ? DriverStatus.OFFERED : DriverStatus.AVAILABLE);
            store.goOffline(CITY, driver);
        }
    }

    // ------------------------------------------------------------------ trips

    @Test
    void confirmingTheAssignmentPutsTheDriverOnTheTrip() {
        reserve(driver, offer);
        store.accept(CITY, driver, offer, t0.plusSeconds(1));

        assertThat(store.confirmOnTrip(CITY, driver, trip, rider)).isEqualTo(ConfirmResult.ON_TRIP);
        assertThat(store.confirmOnTrip(CITY, driver, trip, rider)).as("idempotent").isEqualTo(ConfirmResult.ON_TRIP);
        assertThat(status(driver)).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(store.confirmOnTrip(CITY, driver, UUID.randomUUID(), rider)).isEqualTo(ConfirmResult.COMMITTED_ELSEWHERE);
        assertThat(store.confirmOnTrip(CITY, UUID.randomUUID(), trip, rider)).isEqualTo(ConfirmResult.NOT_ON_SHIFT);
        assertThat(indexed(driver)).isFalse();
    }

    @Test
    void onTripDriversCannotGoOfflineAndKeepTheTripAcrossGoingOnlineAgain() {
        store.confirmOnTrip(CITY, driver, trip, rider);

        assertThat(store.goOffline(CITY, driver)).isEqualTo(GoOfflineResult.REFUSED_ON_TRIP);
        assertThat(store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0.plusSeconds(5), Duration.ofHours(12)))
                .as("app restart mid-trip keeps the trip").isFalse();
        assertThat(status(driver)).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(store.state(CITY, driver).orElseThrow().tripId()).isEqualTo(trip);
    }

    @Test
    void pingsDuringATripMoveTheDriverButNeverReindexThem() {
        store.confirmOnTrip(CITY, driver, trip, rider);
        store.updateLocation(CITY, driver, GeoPoint.of(12.9760, 77.6070), t0.plusSeconds(4), true);
        assertThat(store.state(CITY, driver).orElseThrow().position().lat()).isEqualTo(12.976);
        assertThat(indexed(driver)).isFalse();
    }

    @Test
    void onTripPingsNameTheRiderToForwardThemToUntilTheDriverIsReleased() {
        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(1), true))
                .as("available: nobody to forward to").isEqualTo(new DriverStateRedis.LocationUpdate(DriverStateRedis.UpdateResult.APPLIED, null, null));
        store.confirmOnTrip(CITY, driver, trip, rider);
        assertThat(store.state(CITY, driver).orElseThrow().riderId()).isEqualTo(rider);

        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(2), true))
                .isEqualTo(new DriverStateRedis.LocationUpdate(DriverStateRedis.UpdateResult.APPLIED, trip, rider));
        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(2), true).result())
                .as("a duplicate is not forwarded").isEqualTo(DriverStateRedis.UpdateResult.OUT_OF_ORDER);

        store.release(CITY, driver, trip, fresh);
        assertThat(store.state(CITY, driver).orElseThrow().riderId()).isNull();
        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(3), true).riderId()).isNull();
    }

    @Test
    void cityDriversListsEveryOnShiftDriverOfThatCityWhateverTheirStatus() {
        UUID offered = UUID.randomUUID();
        store.goOnline(CITY, offered, VehicleType.XL, MG_ROAD, t0, Duration.ofHours(12));
        reserve(offered, offer);                                    // also creates offer:{blr}:... keys
        store.confirmOnTrip(CITY, driver, trip, rider);
        UUID elsewhere = UUID.randomUUID();
        store.goOnline("hyd", elsewhere, VehicleType.ECONOMY, GeoPoint.of(17.385, 78.4867), t0, Duration.ofHours(12));
        for (int i = 0; i < 1_200; i++) {                            // more than one SCAN page and one pipeline batch
            store.goOnline(CITY, UUID.randomUUID(), VehicleType.ECONOMY, MG_ROAD, t0, Duration.ofHours(12));
        }

        List<DriverState> all = store.cityDrivers(CITY, 10_000);

        assertThat(all).hasSize(1_202).allSatisfy(d -> assertThat(d.cityId()).isEqualTo(CITY));
        assertThat(all).filteredOn(d -> d.status() == DriverStatus.OFFERED).singleElement()
                .satisfies(d -> assertThat(d.vehicleType()).isEqualTo(VehicleType.XL));
        assertThat(all).filteredOn(d -> d.status() == DriverStatus.ON_TRIP).singleElement()
                .satisfies(d -> assertThat(d.tripId()).isEqualTo(trip));
        assertThat(store.cityDrivers(CITY, 100)).as("bounded").hasSize(100);
        assertThat(store.cityDrivers("hyd", 10)).hasSize(1);
        assertThat(store.cityDrivers("pune", 10)).isEmpty();
    }

    @Test
    void releaseOnlyAppliesToTheDriversOwnTrip() {
        store.confirmOnTrip(CITY, driver, trip, rider);

        assertThat(store.release(CITY, driver, UUID.randomUUID(), fresh)).isFalse();
        assertThat(status(driver)).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(store.release(CITY, driver, trip, fresh)).isTrue();
        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(indexed(driver)).isTrue();
    }

    @Test
    void theSweeperLeavesCommittedDriversAloneButStillCatchesThemAfterRelease() {
        reserve(driver, offer);
        Instant later = t0.plusSeconds(30);

        assertThat(store.markStale(CITY, driver, later.minusSeconds(20), later)).isFalse();
        assertThat(status(driver)).isEqualTo(DriverStatus.OFFERED);
        assertThat(store.staleCandidates(CITY, later.minusSeconds(20), 10)).as("re-check deferred, not dropped").isEmpty();

        store.release(CITY, driver, trip, t0.minusSeconds(20));   // released without new pings
        Instant evenLater = later.plusSeconds(21);
        assertThat(store.staleCandidates(CITY, evenLater.minusSeconds(20), 10)).containsExactly(driver);
        assertThat(store.markStale(CITY, driver, evenLater.minusSeconds(20), evenLater)).isTrue();
        assertThat(indexed(driver)).isFalse();
    }
}
