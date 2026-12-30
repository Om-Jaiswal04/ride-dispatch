package com.ridedispatch.driverstate;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.test.ContainerImages;
import io.lettuce.core.cluster.SlotHash;
import io.lettuce.core.internal.HostAndPort;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.MappingSocketAddressResolver;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisClusterConfiguration;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Sharding by city on Redis Cluster (3 masters). The key schema puts every key of a city in one hash slot
 * ({@code {city}}), so each script touches one node; two cities on different nodes must both work, including
 * mixed-city batches. Any cross-slot key in a script would fail here with CROSSSLOT.
 */
@Testcontainers(disabledWithoutDocker = true)
class DriverStateClusterTest {

    private static final int[] PORTS = {7000, 7001, 7002};

    /** Three cluster-enabled redis-server processes in one container, joined into a cluster that covers all slots. */
    @Container
    static final GenericContainer<?> CLUSTER = new GenericContainer<>(ContainerImages.REDIS)
            .withExposedPorts(7000, 7001, 7002)
            .withCommand("sh", "-c", """
                    for p in 7000 7001 7002; do
                      redis-server --port $p --cluster-enabled yes --cluster-config-file nodes-$p.conf \
                        --protected-mode no --save '' --appendonly no --daemonize yes
                    done
                    sleep 1
                    redis-cli --cluster create 127.0.0.1:7000 127.0.0.1:7001 127.0.0.1:7002 --cluster-replicas 0 --cluster-yes
                    exec tail -f /dev/null
                    """)
            .waitingFor(Wait.forLogMessage(".*All 16384 slots covered.*", 1).withStartupTimeout(Duration.ofMinutes(1)));

    private static LettuceConnectionFactory factory;
    private static ClientResources resources;
    private static StringRedisTemplate redis;
    private static DriverStateRedis store;

    /** Bengaluru and Mumbai: their hash tags fall on different masters of a 3-node cluster. */
    private static final String BLR = "blr";
    private static final String BOM = "bom";
    private static final GeoPoint MG_ROAD = GeoPoint.of(12.9756, 77.6066);
    private static final GeoPoint BANDRA = GeoPoint.of(19.0596, 72.8295);
    private static final Instant T0 = Instant.parse("2026-12-30T10:00:00Z");
    private static final Instant FRESH = T0.minusSeconds(20);   // positions after this count as fresh
    private static final Duration SHIFT = Duration.ofHours(12);

    @BeforeAll
    static void connect() {
        // The nodes announce 127.0.0.1:700x (inside the container); map those to the host's published ports.
        Function<HostAndPort, HostAndPort> toPublished = address -> {
            for (int port : PORTS) {
                if (address.getPort() == port) {
                    return HostAndPort.of(CLUSTER.getHost(), CLUSTER.getMappedPort(port));
                }
            }
            return address;
        };
        resources = ClientResources.builder().socketAddressResolver(MappingSocketAddressResolver.create(toPublished)).build();
        RedisClusterConfiguration cluster = new RedisClusterConfiguration(List.of(CLUSTER.getHost() + ":" + CLUSTER.getMappedPort(7000)));
        factory = new LettuceConnectionFactory(cluster, LettuceClientConfiguration.builder().clientResources(resources).build());
        factory.afterPropertiesSet();
        factory.start();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        store = new DriverStateRedis(redis);
    }

    @AfterAll
    static void disconnect() {
        factory.destroy();
        resources.shutdown();
    }

    private static RedisClusterNode nodeOf(String city) {
        try (RedisClusterConnection connection = factory.getClusterConnection()) {
            return connection.clusterGetNodeForSlot(SlotHash.getSlot(DriverKeys.seen(city)));
        }
    }

    @Test
    void theTwoCitiesLiveOnDifferentNodes() {
        assertThat(nodeOf(BLR).getId()).isNotEqualTo(nodeOf(BOM).getId());
        assertThat(SlotHash.getSlot(DriverKeys.geo(BLR, VehicleType.ECONOMY))).as("hash tag")
                .isEqualTo(SlotHash.getSlot(DriverKeys.driver(BLR, UUID.randomUUID())))
                .isEqualTo(SlotHash.getSlot(DriverKeys.offer(BLR, UUID.randomUUID())));
    }

    @Test
    void everyDriverStateOperationWorksInBothCities() {
        for (String city : List.of(BLR, BOM)) {
            GeoPoint at = city.equals(BLR) ? MG_ROAD : BANDRA;
            GeoPoint near = GeoPoint.of(at.lat() + 0.0004, at.lng() + 0.0004);
            UUID driver = UUID.randomUUID();
            UUID other = UUID.randomUUID();
            UUID trip = UUID.randomUUID();
            UUID offer = UUID.randomUUID();

            assertThat(store.goOnline(city, driver, VehicleType.ECONOMY, at, T0, SHIFT)).isTrue();
            assertThat(store.goOnline(city, other, VehicleType.ECONOMY, at, T0, SHIFT)).isTrue();
            assertThat(store.updateLocation(city, driver, near, T0.plusSeconds(4), true).result())
                    .isEqualTo(DriverStateRedis.UpdateResult.APPLIED);
            assertThat(store.nearby(city, VehicleType.ECONOMY, at, 1_000, 10)).extracting(DriverStateRedis.Nearby::driverId)
                    .contains(driver, other);
            assertThat(store.availableCount(city, VehicleType.ECONOMY)).isGreaterThanOrEqualTo(2);

            // offer → accept → on trip → released
            assertThat(store.reserve(city, driver, trip, offer, T0.plusSeconds(20), FRESH, T0.plusSeconds(5))).isTrue();
            assertThat(store.offer(city, offer)).isPresent();
            assertThat(store.accept(city, driver, offer, T0.plusSeconds(6)).outcome()).isEqualTo(DriverStateRedis.OfferOutcome.OK);
            assertThat(store.confirmOnTrip(city, driver, trip, UUID.randomUUID())).isEqualTo(DriverStateRedis.ConfirmResult.ON_TRIP);
            assertThat(store.release(city, driver, trip, FRESH)).isTrue();

            // offer → declined; offer → expired
            UUID declined = UUID.randomUUID();
            assertThat(store.reserve(city, other, trip, declined, T0.plusSeconds(20), FRESH, T0.plusSeconds(5))).isTrue();
            assertThat(store.decline(city, other, declined, FRESH).outcome()).isEqualTo(DriverStateRedis.OfferOutcome.OK);
            UUID expiring = UUID.randomUUID();
            assertThat(store.reserve(city, other, trip, expiring, T0.plusSeconds(20), FRESH, T0.plusSeconds(5))).isTrue();
            assertThat(store.dueOffers(city, T0.plusSeconds(21), 10)).extracting(DriverStateRedis.DueOffer::offerId).contains(expiring);
            assertThat(store.expire(city, new DriverStateRedis.DueOffer(expiring, other), T0.plusSeconds(21), FRESH)).contains(trip);

            // staleness sweep, operations listing, shift end
            assertThat(store.staleCandidates(city, T0.plusSeconds(60), 10)).isNotEmpty();
            assertThat(store.markStale(city, other, T0.plusSeconds(60), T0.plusSeconds(61))).isTrue();
            assertThat(store.cityDrivers(city, 100)).extracting(DriverState::driverId).contains(driver, other);
            assertThat(store.goOffline(city, other)).isEqualTo(DriverStateRedis.GoOfflineResult.ENDED);
        }
    }

    @Test
    void aBatchMixingCitiesIsRoutedPerCityAndSurvivesALostScriptCache() throws Exception {
        UUID inBlr = UUID.randomUUID();
        UUID inBom = UUID.randomUUID();
        store.goOnline(BLR, inBlr, VehicleType.ECONOMY, MG_ROAD, T0, SHIFT);
        store.goOnline(BOM, inBom, VehicleType.ECONOMY, BANDRA, T0, SHIFT);
        for (int port : PORTS) {   // every node has its own script cache: empty them all
            assertThat(CLUSTER.execInContainer("redis-cli", "-p", Integer.toString(port), "SCRIPT", "FLUSH").getStdout()).contains("OK");
        }

        List<DriverStateRedis.LocationUpdate> updates = store.updateLocations(List.of(
                new DriverStateRedis.LocationCommand(BLR, inBlr, MG_ROAD, T0.plusSeconds(4), true),
                new DriverStateRedis.LocationCommand(BOM, inBom, BANDRA, T0.plusSeconds(4), true),
                new DriverStateRedis.LocationCommand(BOM, UUID.randomUUID(), BANDRA, T0.plusSeconds(4), true)));

        assertThat(updates).extracting(DriverStateRedis.LocationUpdate::result).containsExactly(
                DriverStateRedis.UpdateResult.APPLIED, DriverStateRedis.UpdateResult.APPLIED, DriverStateRedis.UpdateResult.NOT_ONLINE);
        assertThat(store.shiftCities(Set.of(inBlr, inBom))).as("cross-slot MGET of the shift index")
                .isEqualTo(Map.of(inBlr, BLR, inBom, BOM));
    }
}
