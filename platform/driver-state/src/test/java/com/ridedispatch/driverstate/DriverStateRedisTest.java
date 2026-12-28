package com.ridedispatch.driverstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.test.ContainerImages;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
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

/** Every Lua script path against real Redis. */
@Testcontainers(disabledWithoutDocker = true)
class DriverStateRedisTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static DriverStateRedis store;

    private static final String CITY = "blr";
    private static final GeoPoint MG_ROAD = GeoPoint.of(12.9756, 77.6066);
    private static final GeoPoint NEAR_MG_ROAD = GeoPoint.of(12.9760, 77.6070);
    private static final Duration SHIFT = Duration.ofHours(12);

    private final Instant t0 = Instant.parse("2026-12-28T10:00:00Z");
    private UUID driver;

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
    void clean() {
        redis.execute(connection -> {
            connection.serverCommands().flushAll();
            return null;
        }, true);
        driver = UUID.randomUUID();
    }

    private List<DriverStateRedis.Nearby> nearbyEconomy() {
        return store.nearby(CITY, VehicleType.ECONOMY, MG_ROAD, 1_000, 50);
    }

    @Test
    void goingOnlineMakesTheDriverVisibleAndRecordsTheShift() {
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, SHIFT);

        assertThat(store.shiftCity(driver)).contains(CITY);
        assertThat(store.state(CITY, driver)).hasValueSatisfying(s -> {
            assertThat(s.status()).isEqualTo(DriverStatus.AVAILABLE);
            assertThat(s.vehicleType()).isEqualTo(VehicleType.ECONOMY);
            assertThat(s.since()).isEqualTo(t0);
        });
        assertThat(nearbyEconomy()).hasSize(1);
        assertThat(store.nearby(CITY, VehicleType.XL, MG_ROAD, 1_000, 50)).as("other vehicle types").isEmpty();
        assertThat(redis.getExpire(DriverKeys.shift(driver))).isBetween(SHIFT.toSeconds() - 5, SHIFT.toSeconds());
        assertThat(redis.getExpire(DriverKeys.driver(CITY, driver))).isBetween(SHIFT.toSeconds() - 5, SHIFT.toSeconds());
    }

    @Test
    void anewShiftWithAnotherVehicleTypeLeavesNoStaleGeoMembership() {
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, SHIFT);
        store.goOnline(CITY, driver, VehicleType.XL, MG_ROAD, t0.plusSeconds(60), SHIFT);

        assertThat(nearbyEconomy()).isEmpty();
        assertThat(store.nearby(CITY, VehicleType.XL, MG_ROAD, 1_000, 50)).hasSize(1);
    }

    @Test
    void pingsNeverCreateStateForDriversNotOnShift() {
        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0, true).result()).isEqualTo(DriverStateRedis.UpdateResult.NOT_ONLINE);
        assertThat(redis.hasKey(DriverKeys.driver(CITY, driver))).isFalse();
        assertThat(nearbyEconomy()).isEmpty();
    }

    @Test
    void pingsMoveTheDriverAndOutOfOrderPingsAreDropped() {
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, SHIFT);

        assertThat(store.updateLocation(CITY, driver, NEAR_MG_ROAD, t0.plusSeconds(4), true).result()).isEqualTo(DriverStateRedis.UpdateResult.APPLIED);
        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(2), true).result()).isEqualTo(DriverStateRedis.UpdateResult.OUT_OF_ORDER);
        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(4), true).result()).as("duplicate").isEqualTo(DriverStateRedis.UpdateResult.OUT_OF_ORDER);

        GeoPoint stored = store.state(CITY, driver).orElseThrow().position();
        assertThat(stored.lat()).isCloseTo(NEAR_MG_ROAD.lat(), within(1e-9));
        assertThat(stored.lng()).isCloseTo(NEAR_MG_ROAD.lng(), within(1e-9));
        assertThat(store.state(CITY, driver).orElseThrow().lastSeen()).isEqualTo(t0.plusSeconds(4));
    }

    @Test
    void leavingTheServiceAreaHidesTheDriverUntilTheyReturn() {
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, SHIFT);

        store.updateLocation(CITY, driver, GeoPoint.of(13.5, 77.6), t0.plusSeconds(4), false);
        assertThat(store.nearby(CITY, VehicleType.ECONOMY, GeoPoint.of(13.5, 77.6), 5_000, 50)).isEmpty();
        assertThat(store.state(CITY, driver).orElseThrow().status()).isEqualTo(DriverStatus.AVAILABLE);

        store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(8), true);
        assertThat(nearbyEconomy()).hasSize(1);
    }

    @Test
    void staleDriversAreHiddenAndRevivedByTheirNextPing() {
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, SHIFT);
        Instant cutoff = t0.plusSeconds(1);

        assertThat(store.staleCandidates(CITY, cutoff, 100)).containsExactly(driver);
        assertThat(store.markStale(CITY, driver, cutoff, t0.plusSeconds(10))).isTrue();
        assertThat(store.state(CITY, driver).orElseThrow().status()).isEqualTo(DriverStatus.STALE);
        assertThat(nearbyEconomy()).isEmpty();
        assertThat(store.staleCandidates(CITY, cutoff, 100)).as("no longer a candidate").isEmpty();

        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(30), true).result()).isEqualTo(DriverStateRedis.UpdateResult.APPLIED);
        assertThat(store.state(CITY, driver).orElseThrow().status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(nearbyEconomy()).hasSize(1);
    }

    @Test
    void aPingArrivingAfterTheSweepReadItsCandidatesWins() {
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, SHIFT);
        Instant cutoff = t0.plusSeconds(1);
        List<UUID> candidates = store.staleCandidates(CITY, cutoff, 100);   // sweeper reads...

        store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(5), true); // ...a fresh ping lands...

        assertThat(store.markStale(CITY, candidates.getFirst(), cutoff, t0.plusSeconds(10))).isFalse();   // ...and the sweep backs off
        assertThat(store.state(CITY, driver).orElseThrow().status()).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(nearbyEconomy()).hasSize(1);
    }

    @Test
    void goingOfflineRemovesEverythingAndIsIdempotent() {
        store.goOnline(CITY, driver, VehicleType.PREMIUM, MG_ROAD, t0, SHIFT);

        assertThat(store.goOffline(CITY, driver)).isEqualTo(DriverStateRedis.GoOfflineResult.ENDED);
        assertThat(store.goOffline(CITY, driver)).isEqualTo(DriverStateRedis.GoOfflineResult.WAS_NOT_ONLINE);

        assertThat(store.shiftCity(driver)).isEmpty();
        assertThat(store.state(CITY, driver)).isEmpty();
        assertThat(store.staleCandidates(CITY, t0.plusSeconds(3600), 100)).isEmpty();
        assertThat(store.availableCount(CITY, VehicleType.PREMIUM)).isZero();
        assertThat(store.updateLocation(CITY, driver, MG_ROAD, t0.plusSeconds(5), true).result()).isEqualTo(DriverStateRedis.UpdateResult.NOT_ONLINE);
    }

    @Test
    void shiftCitiesResolvesABatchInOneCall() {
        UUID other = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        store.goOnline(CITY, driver, VehicleType.ECONOMY, MG_ROAD, t0, SHIFT);
        store.goOnline(CITY, other, VehicleType.XL, MG_ROAD, t0, SHIFT);

        assertThat(store.shiftCities(List.of(driver, other, offline))).isEqualTo(Map.of(driver, CITY, other, CITY));
    }

    @Test
    void leaseIsExclusiveRenewableAndExpires() throws InterruptedException {
        Duration ttl = Duration.ofMillis(300);
        assertThat(store.tryAcquireLease("sweeper:{blr}", "a", ttl)).isTrue();
        assertThat(store.tryAcquireLease("sweeper:{blr}", "b", ttl)).isFalse();
        assertThat(store.tryAcquireLease("sweeper:{blr}", "a", ttl)).as("renewal by the holder").isTrue();
        Thread.sleep(450);
        assertThat(store.tryAcquireLease("sweeper:{blr}", "b", ttl)).as("taken over after expiry").isTrue();
    }

    @Test
    void nearbySearchMatchesBruteForceHaversine() {
        Random random = new Random(42);   // deterministic
        List<GeoPoint> positions = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            GeoPoint p = GeoPoint.of(12.85 + random.nextDouble() * 0.30, 77.45 + random.nextDouble() * 0.35);
            positions.add(p);
            store.goOnline(CITY, UUID.randomUUID(), VehicleType.ECONOMY, p, t0, SHIFT);
        }
        assertThat(store.availableCount(CITY, VehicleType.ECONOMY)).isEqualTo(2_000);

        for (int q = 0; q < 25; q++) {
            GeoPoint center = GeoPoint.of(12.90 + random.nextDouble() * 0.20, 77.50 + random.nextDouble() * 0.25);
            double radius = 300 + random.nextDouble() * 2_700;
            List<GeoPoint> found = store.nearby(CITY, VehicleType.ECONOMY, center, radius, 2_000).stream()
                    .map(DriverStateRedis.Nearby::position).toList();

            // Redis uses a slightly different Earth radius and geohash-quantized coordinates (< 1 m), so allow 0.5%.
            long surelyInside = positions.stream().filter(p -> p.distanceMetersTo(center) <= radius * 0.995).count();
            long possiblyInside = positions.stream().filter(p -> p.distanceMetersTo(center) <= radius * 1.005).count();
            assertThat((long) found.size()).as("query %d", q).isBetween(surelyInside, possiblyInside);
            double previous = 0;
            for (GeoPoint p : found) {
                double d = p.distanceMetersTo(center);
                assertThat(d).isLessThanOrEqualTo(radius * 1.005);
                assertThat(d).as("nearest first").isGreaterThanOrEqualTo(previous - 1.0);
                previous = d;
            }
        }
    }
}
