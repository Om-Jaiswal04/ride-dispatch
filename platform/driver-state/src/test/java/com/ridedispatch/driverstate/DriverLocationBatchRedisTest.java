package com.ridedispatch.driverstate;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.test.ContainerImages;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * {@link DriverStateRedis#updateLocations} (one shared round trip) must be indistinguishable from one
 * {@link DriverStateRedis#updateLocation} per ping: same replies, same Redis state, for every script path.
 */
@Testcontainers(disabledWithoutDocker = true)
class DriverLocationBatchRedisTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static StringRedisTemplate redis;
    private static DriverStateRedis store;

    private static final String CITY = "blr";
    private static final Instant T0 = Instant.parse("2026-12-30T10:00:00Z");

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
        flushAll();
    }

    private static void flushAll() {
        redis.execute(connection -> {
            connection.serverCommands().flushAll();
            return null;
        }, true);
    }

    /** What a driver is doing before the batch arrives. */
    private enum Setup { NOT_ON_SHIFT, AVAILABLE, STALE, OFFERED, ON_TRIP }

    private record Driver(UUID id, Setup setup, UUID trip, UUID rider, UUID offer) {
    }

    private static GeoPoint point(Random random) {
        return GeoPoint.of(12.90 + random.nextDouble() * 0.1, 77.55 + random.nextDouble() * 0.1);
    }

    private static List<Driver> drivers(Random random, int count) {
        List<Driver> drivers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            drivers.add(new Driver(new UUID(7, i), Setup.values()[random.nextInt(Setup.values().length)],
                    new UUID(8, i), new UUID(9, i), new UUID(10, i)));
        }
        return drivers;
    }

    /** Puts every driver in its starting state; deterministic for one seed. */
    private static void arrange(List<Driver> drivers, long seed) {
        Random random = new Random(seed);
        for (Driver d : drivers) {
            GeoPoint at = point(random);
            if (d.setup() == Setup.NOT_ON_SHIFT) {
                continue;
            }
            store.goOnline(CITY, d.id(), VehicleType.ECONOMY, at, T0, Duration.ofHours(12));
            store.updateLocation(CITY, d.id(), at, T0.plusSeconds(10), true);   // last ping at T0+10s
            switch (d.setup()) {
                case STALE -> store.markStale(CITY, d.id(), T0.plusSeconds(10), T0.plusSeconds(30));
                case OFFERED -> store.reserve(CITY, d.id(), d.trip(), d.offer(), T0.plusSeconds(40), T0, T0.plusSeconds(11));
                case ON_TRIP -> {
                    store.reserve(CITY, d.id(), d.trip(), d.offer(), T0.plusSeconds(40), T0, T0.plusSeconds(11));
                    store.accept(CITY, d.id(), d.offer(), T0.plusSeconds(12));
                    store.confirmOnTrip(CITY, d.id(), d.trip(), d.rider());
                }
                default -> { }
            }
        }
    }

    /** One ping per driver: newer, older or equal to the last one, inside or outside the service area. */
    private static List<DriverStateRedis.LocationCommand> pings(List<Driver> drivers, long seed) {
        Random random = new Random(seed);
        List<DriverStateRedis.LocationCommand> pings = new ArrayList<>();
        for (Driver d : drivers) {
            Instant at = switch (random.nextInt(4)) {
                case 0 -> T0.plusSeconds(5);    // out of order
                case 1 -> T0.plusSeconds(10);   // duplicate timestamp
                default -> T0.plusSeconds(14);  // newer
            };
            pings.add(new DriverStateRedis.LocationCommand(CITY, d.id(), point(random), at, random.nextInt(5) != 0));
        }
        return pings;
    }

    /** Every key's full contents, comparable across runs. */
    private static Map<String, Object> snapshot() {
        Map<String, Object> state = new TreeMap<>();
        Set<String> keys = redis.keys("*");
        for (String key : keys) {
            DataType type = redis.type(key);
            state.put(key, switch (type) {
                case HASH -> new TreeMap<>(redis.opsForHash().entries(key));
                case ZSET -> String.valueOf(redis.opsForZSet().rangeWithScores(key, 0, -1));
                case STRING -> String.valueOf(redis.opsForValue().get(key));
                default -> type.name();
            });
        }
        return state;
    }

    @Test
    void aBatchGivesTheSameRepliesAndTheSameStateAsOneCallPerPing() {
        for (long seed = 1; seed <= 5; seed++) {
            List<Driver> drivers = drivers(new Random(seed), 300);
            List<DriverStateRedis.LocationCommand> pings = pings(drivers, seed);

            flushAll();
            arrange(drivers, seed);
            List<DriverStateRedis.LocationUpdate> oneByOne = new ArrayList<>();
            for (DriverStateRedis.LocationCommand p : pings) {
                oneByOne.add(store.updateLocation(p.city(), p.driverId(), p.position(), p.receivedAt(), p.inServiceArea()));
            }
            Map<String, Object> expected = snapshot();

            flushAll();
            arrange(drivers, seed);
            List<DriverStateRedis.LocationUpdate> batched = store.updateLocations(pings);

            assertThat(batched).as("seed %d replies", seed).isEqualTo(oneByOne);
            assertThat(snapshot()).as("seed %d state", seed).isEqualTo(expected);
            assertThat(oneByOne).extracting(DriverStateRedis.LocationUpdate::result).as("every outcome is exercised")
                    .contains(DriverStateRedis.UpdateResult.values());
            assertThat(oneByOne).as("on-trip pings name the rider").anyMatch(u -> u.riderId() != null);
        }
    }

    @Test
    void recoversWhenRedisHasLostItsScriptCache() {
        UUID driver = UUID.randomUUID();
        store.goOnline(CITY, driver, VehicleType.ECONOMY, GeoPoint.of(12.9756, 77.6066), T0, Duration.ofHours(12));
        store.updateLocation(CITY, driver, GeoPoint.of(12.9756, 77.6066), T0.plusSeconds(1), true);   // script now cached
        redis.execute(connection -> {
            connection.scriptingCommands().scriptFlush();   // e.g. a Redis restart or failover
            return null;
        }, true);

        List<DriverStateRedis.LocationUpdate> updates = store.updateLocations(List.of(
                new DriverStateRedis.LocationCommand(CITY, driver, GeoPoint.of(12.9760, 77.6070), T0.plusSeconds(5), true),
                new DriverStateRedis.LocationCommand(CITY, UUID.randomUUID(), GeoPoint.of(12.9760, 77.6070), T0.plusSeconds(5), true)));

        assertThat(updates).extracting(DriverStateRedis.LocationUpdate::result)
                .containsExactly(DriverStateRedis.UpdateResult.APPLIED, DriverStateRedis.UpdateResult.NOT_ONLINE);
        assertThat(store.state(CITY, driver).orElseThrow().position().lat()).isEqualTo(12.976);
    }

    @Test
    void anEmptyBatchTouchesNothing() {
        assertThat(store.updateLocations(List.of())).isEmpty();
    }
}
