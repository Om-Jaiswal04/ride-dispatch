package com.ridedispatch.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.common.test.KafkaContainerConfig;
import com.ridedispatch.common.test.RedisContainerConfig;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.dispatch.application.DispatchErrorCode;
import com.ridedispatch.dispatch.application.DispatchService;
import com.ridedispatch.dispatch.application.DispatchSession;
import com.ridedispatch.dispatch.application.Notifier;
import com.ridedispatch.dispatch.application.SessionStore;
import com.ridedispatch.dispatch.application.TripCommands;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.driverstate.DriverStatus;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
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
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

/** The dispatch lifecycle against real Redis (scripts, pollers, leases) with an in-memory trip-service. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rd.dispatch.offer-timeout=2s",
        "rd.dispatch.search-deadline=6s",
        "rd.dispatch.empty-search-retry=500ms",
        "rd.dispatch.confirm-retry=300ms"})
@Import({RedisContainerConfig.class, KafkaContainerConfig.class, DispatchFlowIntegrationTest.TestBeans.class})
class DispatchFlowIntegrationTest {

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

        @Bean
        NewTopic tripEvents() {
            return new NewTopic(Topics.TRIP_EVENTS, 3, (short) 1);
        }

        @Bean
        NewTopic tripEventsDlt() {
            return new NewTopic(Topics.deadLetterOf(Topics.TRIP_EVENTS), 3, (short) 1);
        }
    }

    static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    static final String CITY = "blr";
    static final GeoPoint PICKUP = GeoPoint.of(12.9756, 77.6066);   // MG Road

    @DynamicPropertySource
    static void jwks(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @LocalServerPort
    int port;

    @Autowired
    DispatchService dispatch;

    @Autowired
    SessionStore sessions;

    @Autowired
    DriverStateRedis drivers;

    @Autowired
    FakeTripService tripService;

    @Autowired
    RecordingNotifier notifier;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    KafkaAdmin kafkaAdmin;

    @Autowired
    Clock clock;

    @BeforeEach
    void reset() {
        redis.execute(c -> {
            c.serverCommands().flushAll();
            return null;
        }, true);
        tripService.reset();
        notifier.reset();
    }

    // ------------------------------------------------------------------ helpers

    /** A driver online {@code metersNorth} of the pickup. */
    UUID driverAt(double metersNorth) {
        return driverAt(metersNorth, VehicleType.ECONOMY);
    }

    UUID driverAt(double metersNorth, VehicleType type) {
        UUID id = UUID.randomUUID();
        drivers.goOnline(CITY, id, type, GeoPoint.of(PICKUP.lat() + metersNorth / 111_320.0, PICKUP.lng()), clock.instant(),
                Duration.ofHours(12));
        return id;
    }

    UUID requestTrip() {
        UUID tripId = UUID.randomUUID();
        dispatch.onTripRequested(requested(tripId));
        return tripId;
    }

    TripEvents.TripRequested requested(UUID tripId) {
        return new TripEvents.TripRequested(tripId, UUID.randomUUID(), CITY, VehicleType.ECONOMY,
                new TripEvents.Location(PICKUP.lat(), PICKUP.lng()), new TripEvents.Location(12.9352, 77.6245),
                "150.00", "INR", clock.instant(), "8861892593fffff");
    }

    RecordingNotifier.OfferSent awaitOffer(UUID tripId, int nth) {
        await().atMost(Duration.ofSeconds(10)).until(() -> notifier.offersFor(tripId).size() >= nth);
        return notifier.offersFor(tripId).get(nth - 1);
    }

    DriverStatus status(UUID driver) {
        return drivers.state(CITY, driver).orElseThrow().status();
    }

    DispatchSession.Status sessionStatus(UUID tripId) {
        return sessions.load(CITY, tripId).orElseThrow().status();
    }

    // ------------------------------------------------------------------ matching

    @Test
    void theNearestAvailableDriverGetsTheOffer() {
        UUID far = driverAt(800);
        UUID near = driverAt(300);
        UUID trip = requestTrip();

        RecordingNotifier.OfferSent offer = awaitOffer(trip, 1);

        assertThat(offer.driverId()).isEqualTo(near);
        assertThat(offer.distanceMeters()).isBetween(250.0, 350.0);
        assertThat(status(near)).isEqualTo(DriverStatus.OFFERED);
        assertThat(status(far)).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(sessionStatus(trip)).isEqualTo(DispatchSession.Status.OFFERED);
    }

    @Test
    void aDeclineMovesTheOfferToTheNextNearestDriver() {
        UUID near = driverAt(300);
        UUID next = driverAt(600);
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent first = awaitOffer(trip, 1);

        dispatch.decline(near, first.offerId());

        assertThat(awaitOffer(trip, 2).driverId()).isEqualTo(next);
        assertThat(status(near)).as("back to matching").isEqualTo(DriverStatus.AVAILABLE);
    }

    @Test
    void anUnansweredOfferExpiresAndMovesOn() {
        UUID near = driverAt(300);
        UUID next = driverAt(600);
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent first = awaitOffer(trip, 1);

        assertThat(awaitOffer(trip, 2).driverId()).isEqualTo(next);
        assertThat(notifier.closed).contains(new RecordingNotifier.Closed(near, first.offerId(), "EXPIRED"));
        assertThat(status(near)).isEqualTo(DriverStatus.AVAILABLE);
        assertThatThrownBy(() -> dispatch.accept(near, first.offerId())).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(DispatchErrorCode.OFFER_CLOSED);
    }

    @Test
    void acceptingAssignsTheTripAndIsIdempotent() {
        UUID driver = driverAt(300);
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent offer = awaitOffer(trip, 1);

        DispatchService.AcceptResult result = dispatch.accept(driver, offer.offerId());

        assertThat(result).isEqualTo(new DispatchService.AcceptResult(trip, true));
        assertThat(tripService.assignedDriverByTrip).containsEntry(trip, driver);
        assertThat(status(driver)).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(sessionStatus(trip)).isEqualTo(DispatchSession.Status.DONE);
        assertThat(dispatch.accept(driver, offer.offerId())).as("retry").isEqualTo(result);
        assertThat(dispatch.currentOffer(driver)).isEmpty();
    }

    @Test
    void theSearchExpandsOutwardWhenNearbyRingsAreEmpty() {
        UUID distant = driverAt(2_000);
        UUID trip = requestTrip();
        assertThat(awaitOffer(trip, 1).driverId()).isEqualTo(distant);
        assertThat(sessions.load(CITY, trip).orElseThrow().ring()).isEqualTo(1);
    }

    @Test
    void driversOfOtherVehicleTypesAndStaleDriversAreNeverOffered() {
        driverAt(200, VehicleType.XL);
        UUID stale = UUID.randomUUID();
        drivers.goOnline(CITY, stale, VehicleType.ECONOMY, PICKUP, clock.instant().minusSeconds(60), Duration.ofHours(12));
        UUID trip = requestTrip();

        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3)).until(() -> notifier.offersFor(trip).isEmpty());
    }

    @Test
    void withNoDriversTheTripEndsAsNoDriverFoundAfterTheDeadline() {
        UUID trip = requestTrip();
        await().atMost(Duration.ofSeconds(12)).until(() -> tripService.noDriverFound.contains(trip));
        assertThat(sessionStatus(trip)).isEqualTo(DispatchSession.Status.DONE);
        assertThat(notifier.offersFor(trip)).isEmpty();
    }

    @Test
    void aDriverComingOnlineDuringTheSearchIsFound() throws InterruptedException {
        UUID trip = requestTrip();
        Thread.sleep(1_000);
        UUID late = driverAt(400);
        assertThat(awaitOffer(trip, 1).driverId()).isEqualTo(late);
    }

    @Test
    void duplicateTripRequestedEventsStartOneSearch() {
        driverAt(300);
        driverAt(500);
        UUID trip = UUID.randomUUID();
        dispatch.onTripRequested(requested(trip));
        dispatch.onTripRequested(requested(trip));
        awaitOffer(trip, 1);
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(2)).until(() -> notifier.offersFor(trip).size() == 1);
    }

    // ------------------------------------------------------------------ cancellations and refusals

    @Test
    void cancellingWhileADriverHoldsTheOfferReleasesThem() {
        UUID driver = driverAt(300);
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent offer = awaitOffer(trip, 1);

        tripService.cancel(trip);
        dispatch.onTripCancelled(cancelled(trip, null, "SEARCHING"));

        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(notifier.closed).contains(new RecordingNotifier.Closed(driver, offer.offerId(), "TRIP_CANCELLED"));
        assertThatThrownBy(() -> dispatch.accept(driver, offer.offerId())).isInstanceOf(ApiException.class);
        assertThat(sessionStatus(trip)).isEqualTo(DispatchSession.Status.DONE);
    }

    @Test
    void cancellingAfterAssignmentFreesTheDriver() {
        UUID driver = driverAt(300);
        UUID trip = requestTrip();
        dispatch.accept(driver, awaitOffer(trip, 1).offerId());

        tripService.cancel(trip);
        dispatch.onTripCancelled(cancelled(trip, driver, "DRIVER_ASSIGNED"));

        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);
    }

    @Test
    void completingTheTripReturnsTheDriverToServiceAndStopsForwardingTheirPings() throws Exception {
        UUID driver = driverAt(300);
        UUID trip = requestTrip();
        dispatch.accept(driver, awaitOffer(trip, 1).offerId());
        UUID rider = sessions.load(CITY, trip).orElseThrow().riderId();
        assertThat(drivers.state(CITY, driver).orElseThrow().riderId()).as("recorded for location forwarding").isEqualTo(rider);

        TripEvents.TripCompleted completed = new TripEvents.TripCompleted(trip, rider, driver, CITY, "182.00", "INR", clock.instant());
        String envelope = JsonMapper.builder().build().writeValueAsString(
                EventEnvelope.create(TripEvents.COMPLETED, 1, trip.toString(), "trip-service", completed, clock));
        kafka.send(Topics.TRIP_EVENTS, trip.toString(), envelope).get();

        await().atMost(Duration.ofSeconds(15)).until(() -> status(driver) == DriverStatus.AVAILABLE);
        assertThat(drivers.state(CITY, driver).orElseThrow().riderId()).isNull();
        dispatch.onTripCompleted(completed);   // redelivery is harmless
        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);

        UUID next = requestTrip();
        assertThat(awaitOffer(next, 1).driverId()).as("back in the index").isEqualTo(driver);
    }

    @Test
    void aLateCompletionEventCannotFreeADriverFromTheirNextTrip() {
        UUID driver = driverAt(300);
        UUID first = requestTrip();
        dispatch.accept(driver, awaitOffer(first, 1).offerId());
        tripService.complete(first);
        dispatch.onTripCompleted(new TripEvents.TripCompleted(first, UUID.randomUUID(), driver, CITY, "100.00", "INR", clock.instant()));
        UUID second = requestTrip();
        dispatch.accept(driver, awaitOffer(second, 1).offerId());

        dispatch.onTripCompleted(new TripEvents.TripCompleted(first, UUID.randomUUID(), driver, CITY, "100.00", "INR", clock.instant()));

        assertThat(status(driver)).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(drivers.state(CITY, driver).orElseThrow().tripId()).isEqualTo(second);
    }

    @Test
    void ifTripServiceRefusesTheAssignmentTheDriverIsReleased() {
        UUID driver = driverAt(300);
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent offer = awaitOffer(trip, 1);
        tripService.cancel(trip);   // cancelled in trip-service, event not delivered yet

        assertThatThrownBy(() -> dispatch.accept(driver, offer.offerId())).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(DispatchErrorCode.TRIP_UNAVAILABLE);
        assertThat(status(driver)).isEqualTo(DriverStatus.AVAILABLE);
        assertThat(sessionStatus(trip)).isEqualTo(DispatchSession.Status.DONE);
    }

    @Test
    void whenTripServiceIsUnreachableTheAcceptIsConfirmedLater() {
        UUID driver = driverAt(300);
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent offer = awaitOffer(trip, 1);
        tripService.unavailable = true;

        DispatchService.AcceptResult pending = dispatch.accept(driver, offer.offerId());

        assertThat(pending.confirmed()).isFalse();
        assertThat(sessionStatus(trip)).isEqualTo(DispatchSession.Status.CONFIRMING);
        assertThat(status(driver)).as("still reserved while unknown").isEqualTo(DriverStatus.OFFERED);

        tripService.unavailable = false;
        await().atMost(Duration.ofSeconds(5)).until(() -> sessionStatus(trip) == DispatchSession.Status.DONE);
        assertThat(status(driver)).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(tripService.assignedDriverByTrip).containsEntry(trip, driver);
    }

    @Test
    void theAssignmentEventResolvesAnAmbiguousTimeout() {
        UUID driver = driverAt(300);
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent offer = awaitOffer(trip, 1);
        tripService.unavailable = true;
        tripService.applyWhileUnavailable = true;   // assignment happened, but the response was lost

        assertThat(dispatch.accept(driver, offer.offerId()).confirmed()).isFalse();
        dispatch.onDriverAssigned(new TripEvents.TripDriverAssigned(trip, UUID.randomUUID(), driver, CITY, clock.instant()));

        assertThat(status(driver)).isEqualTo(DriverStatus.ON_TRIP);
        assertThat(sessionStatus(trip)).isEqualTo(DispatchSession.Status.DONE);
    }

    @Test
    void afterADriverCancelsTheTripIsReofferedToSomeoneElse() {
        UUID first = driverAt(300);
        UUID second = driverAt(700);
        UUID trip = requestTrip();
        dispatch.accept(first, awaitOffer(trip, 1).offerId());
        tripService.cancel(trip);   // trip-service moved it back to SEARCHING (simplified: clears assignment)
        tripService.cancelled.remove(trip);

        dispatch.onReturnedToSearching(new TripEvents.TripReturnedToSearching(trip, UUID.randomUUID(), first, CITY,
                VehicleType.ECONOMY, new TripEvents.Location(PICKUP.lat(), PICKUP.lng()), clock.instant()));

        assertThat(awaitOffer(trip, 2).driverId()).as("never the driver who cancelled").isEqualTo(second);
        assertThat(status(first)).isEqualTo(DriverStatus.AVAILABLE);
    }

    private TripEvents.TripCancelled cancelled(UUID trip, UUID driver, String previousStatus) {
        return new TripEvents.TripCancelled(trip, UUID.randomUUID(), driver, CITY, "RIDER", null, previousStatus, clock.instant(), null, null);
    }

    // ------------------------------------------------------------------ REST and Kafka wiring

    @Test
    void driversAcceptDeclineAndPollOffersOverHttp() {
        UUID driver = driverAt(300);
        UUID other = driverAt(600);
        HttpTestClient http = new HttpTestClient(port);
        String token = TOKENS.token(driver, "DRIVER");
        UUID trip = requestTrip();
        RecordingNotifier.OfferSent offer = awaitOffer(trip, 1);

        Response current = http.get("/api/v1/offers/current", token);
        assertThat(current.status()).isEqualTo(200);
        assertThat(current.text("offerId")).isEqualTo(offer.offerId().toString());
        assertThat(http.post("/api/v1/offers/" + offer.offerId() + "/accept", null, TOKENS.token(other, "DRIVER")).status())
                .as("someone else's offer").isEqualTo(404);
        assertThat(http.post("/api/v1/offers/" + offer.offerId() + "/accept", null, TOKENS.token(UUID.randomUUID(), "RIDER")).status())
                .isEqualTo(403);

        Response accepted = http.post("/api/v1/offers/" + offer.offerId() + "/accept", null, token);
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.text("status")).isEqualTo("ASSIGNED");
        assertThat(accepted.text("tripId")).isEqualTo(trip.toString());
        assertThat(http.get("/api/v1/offers/current", token).status()).isEqualTo(204);
    }

    @Test
    void tripEventsFromKafkaStartSearchesAndMalformedOnesAreDeadLettered() throws Exception {
        driverAt(300);
        UUID trip = UUID.randomUUID();
        JsonMapper json = JsonMapper.builder().build();
        String envelope = json.writeValueAsString(EventEnvelope.create(TripEvents.REQUESTED, 1, trip.toString(),
                "trip-service", requested(trip), clock));
        kafka.send(Topics.TRIP_EVENTS, trip.toString(), "{ this is not json").get();
        kafka.send(Topics.TRIP_EVENTS, trip.toString(), envelope).get();

        awaitOffer(trip, 1);

        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> dlt = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            dlt.subscribe(List.of(Topics.deadLetterOf(Topics.TRIP_EVENTS)));
            await().atMost(Duration.ofSeconds(15)).until(() -> {
                for (var r : dlt.poll(Duration.ofMillis(300))) {
                    if (r.value().contains("this is not json")) {
                        return true;
                    }
                }
                return false;
            });
        }
    }
}
