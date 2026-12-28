package com.ridedispatch.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.KafkaContainerConfig;
import com.ridedispatch.common.test.RedisContainerConfig;
import com.ridedispatch.dispatch.application.DispatchService;
import com.ridedispatch.dispatch.application.Notifier;
import com.ridedispatch.dispatch.application.TripCommands;
import com.ridedispatch.driverstate.DriverKeys;
import com.ridedispatch.driverstate.DriverState;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.driverstate.DriverStatus;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * PLAN.md §13 showcase: 1,000 riders and 300 drivers in one small area, all at once. Drivers accept after a random
 * delay and decline 10% of offers. Must hold: no driver ever holds two offers or two trips, every driver ends up on
 * exactly one trip, every other trip ends as NO_DRIVER_FOUND, and live state agrees with the source of truth.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "rd.dispatch.offer-timeout=2s",
        "rd.dispatch.search-deadline=25s",
        "rd.dispatch.empty-search-retry=500ms"})
@Import({RedisContainerConfig.class, KafkaContainerConfig.class, ConcurrencyShowcaseTest.TestBeans.class})
class ConcurrencyShowcaseTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        FakeTripService fakeTripService() {
            return new FakeTripService();
        }

        @Bean
        @Primary
        TripCommands testTripCommands(FakeTripService fake) {
            return fake;
        }

        @Bean
        RecordingNotifier recordingNotifier() {
            return new RecordingNotifier();
        }

        @Bean
        @Primary
        Notifier testNotifier(RecordingNotifier notifier) {
            return notifier;
        }
    }

    static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    static final String CITY = "blr";
    static final int DRIVERS = 300;
    static final int TRIPS = 1_000;

    @DynamicPropertySource
    static void jwks(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @Autowired
    DispatchService dispatch;

    @Autowired
    DriverStateRedis drivers;

    @Autowired
    FakeTripService tripService;

    @Autowired
    RecordingNotifier notifier;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    Clock clock;

    @Test
    void oneThousandRidersThreeHundredDriversNoDoubleAssignment() {
        Random random = new Random(7);
        // ~1.1 km × 1.1 km around MG Road: everyone competes for the same drivers.
        List<UUID> driverIds = new ArrayList<>();
        for (int i = 0; i < DRIVERS; i++) {
            UUID id = UUID.randomUUID();
            driverIds.add(id);
            drivers.goOnline(CITY, id, VehicleType.ECONOMY, near(random), clock.instant(), Duration.ofHours(12));
        }
        // Drivers keep pinging so they stay fresh for the whole search window.
        ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();
        java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
        background.submit(() -> {
            while (running.get()) {
                for (UUID id : driverIds) {
                    drivers.state(CITY, id).ifPresent(s -> drivers.updateLocation(CITY, id, s.position(), clock.instant(), true));
                }
                sleep(2_000);
            }
        });

        AtomicInteger declines = new AtomicInteger();
        notifier.onOffer = offer -> background.submit(() -> {
            sleep(ThreadLocalRandom.current().nextLong(300));
            try {
                if (ThreadLocalRandom.current().nextInt(10) == 0) {
                    dispatch.decline(offer.driverId(), offer.offerId());
                    declines.incrementAndGet();
                } else {
                    dispatch.accept(offer.driverId(), offer.offerId());
                }
            } catch (RuntimeException expected) {
                // offer already expired/closed: fine
            }
        });

        long started = System.nanoTime();
        List<UUID> tripIds = new ArrayList<>();
        try (ExecutorService riders = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < TRIPS; i++) {
                UUID tripId = UUID.randomUUID();
                tripIds.add(tripId);
                GeoPoint pickup = near(random);
                riders.submit(() -> dispatch.onTripRequested(new TripEvents.TripRequested(tripId, UUID.randomUUID(), CITY,
                        VehicleType.ECONOMY, new TripEvents.Location(pickup.lat(), pickup.lng()),
                        new TripEvents.Location(12.93, 77.62), "150.00", "INR", clock.instant(), null)));
            }
        }

        await().atMost(Duration.ofSeconds(120)).pollInterval(Duration.ofSeconds(1)).until(() -> tripService.settled() == TRIPS);
        running.set(false);
        long seconds = Duration.ofNanos(System.nanoTime() - started).toSeconds();

        // --- source of truth (trip-service) ---
        Map<UUID, UUID> assigned;
        synchronized (tripService) {
            assigned = new HashMap<>(tripService.assignedDriverByTrip);
            assertThat(tripService.driverBusyAnswers).as("a driver held two offers at once").isZero();
            assertThat(tripService.noDriverFound).hasSize(TRIPS - DRIVERS);
        }
        assertThat(assigned).hasSize(DRIVERS);
        assertThat(new HashSet<>(assigned.values())).as("each driver on exactly one trip").hasSize(DRIVERS)
                .containsExactlyInAnyOrderElementsOf(driverIds);

        // --- live state agrees ---
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            for (Map.Entry<UUID, UUID> e : assigned.entrySet()) {
                DriverState state = drivers.state(CITY, e.getValue()).orElseThrow();
                assertThat(state.status()).isEqualTo(DriverStatus.ON_TRIP);
                assertThat(state.tripId()).isEqualTo(e.getKey());
            }
            assertThat(redis.opsForZSet().zCard(DriverKeys.offerExpiry(CITY))).as("no offers left pending").isZero();
            assertThat(redis.opsForZSet().zCard("dispatch:due:{" + CITY + "}")).as("no sessions left scheduled").isZero();
        });
        assertThat(drivers.availableCount(CITY, VehicleType.ECONOMY)).isZero();

        System.out.printf("SHOWCASE: %d trips / %d drivers settled in %d s; offers=%d declines=%d expired+closed=%d assignCalls=%d%n",
                TRIPS, DRIVERS, seconds, notifier.offers.size(), declines.get(), notifier.closed.size(), tripService.assignCalls);
        background.shutdownNow();
    }

    private static GeoPoint near(Random random) {
        return GeoPoint.of(12.9706 + random.nextDouble() * 0.01, 77.6016 + random.nextDouble() * 0.01);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
