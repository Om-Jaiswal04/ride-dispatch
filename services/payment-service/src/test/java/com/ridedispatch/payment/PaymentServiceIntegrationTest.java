package com.ridedispatch.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.KafkaContainerConfig;
import com.ridedispatch.common.test.PostgresContainerConfig;
import com.ridedispatch.mockpsp.Faults;
import com.ridedispatch.mockpsp.PspHttpServer;
import com.ridedispatch.mockpsp.PspLedger;
import com.ridedispatch.payment.application.PaymentEventPublisher;
import com.ridedispatch.payment.application.PaymentProcessor;
import com.ridedispatch.payment.application.PaymentRepository;
import com.ridedispatch.payment.application.PspClient;
import com.ridedispatch.payment.application.Transactions;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

/** The saga for real: Postgres, Kafka, and the mock provider over HTTP (in-process) with scripted faults. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rd.payments.psp.api-key=sk_test",
        "rd.payments.psp.connect-timeout=500ms",
        "rd.payments.psp.timeout=1s",
        "rd.payments.worker.lease=6s",
        "rd.payments.worker.interval=100ms",
        "spring.kafka.consumer.auto-offset-reset=earliest"})
@Import({PostgresContainerConfig.class, KafkaContainerConfig.class, PaymentServiceIntegrationTest.Topics_.class})
class PaymentServiceIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Topics_ {
        @Bean
        NewTopic tripEvents() {
            return new NewTopic(Topics.TRIP_EVENTS, 3, (short) 1);
        }

        @Bean
        NewTopic tripEventsDlt() {
            return new NewTopic(Topics.deadLetterOf(Topics.TRIP_EVENTS), 3, (short) 1);
        }

        @Bean
        NewTopic paymentEvents() {
            return new NewTopic(Topics.PAYMENT_EVENTS, 3, (short) 1);
        }
    }

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final PspLedger LEDGER = new PspLedger(3);
    private static final PspHttpServer PSP;

    static {
        try {
            PSP = new PspHttpServer(LEDGER, "sk_test", "127.0.0.1", 0).start();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
        registry.add("rd.payments.psp.base-url", PSP::baseUrl);
    }

    @AfterAll
    static void stop() {
        JWKS.close();
        PSP.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    KafkaAdmin kafkaAdmin;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PaymentRepository payments;

    @Autowired
    PspClient psp;

    @Autowired
    PaymentEventPublisher publisher;

    @Autowired
    Transactions tx;

    private UUID rider;

    @BeforeEach
    void setUp() {
        LEDGER.reset(3);
        LEDGER.setFaults(new Faults(0, 0, 0, 0, 3_000));   // a "timeout after success" answers after 3 s (client: 1 s)
        listeners.getListenerContainers().forEach(c -> ContainerTestUtils.waitForAssignment(c, 3));
        rider = UUID.randomUUID();
    }

    // ------------------------------------------------------------------ helpers

    private void publish(UUID eventId, String type, UUID trip, Object payload) {
        EventEnvelope<?> envelope = new EventEnvelope<>(eventId, type, 1, trip.toString(), Instant.now(), "trip-service", payload);
        try {
            kafka.send(Topics.TRIP_EVENTS, trip.toString(), JSON.writeValueAsString(envelope)).get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private UUID requested(String estimate) {
        UUID trip = UUID.randomUUID();
        publish(UUID.randomUUID(), TripEvents.REQUESTED, trip, new TripEvents.TripRequested(trip, rider, "blr", VehicleType.ECONOMY,
                new TripEvents.Location(12.97, 77.60), new TripEvents.Location(12.93, 77.62), estimate, "INR", Instant.now(), null));
        return trip;
    }

    private void completed(UUID eventId, UUID trip, String fare) {
        publish(eventId, TripEvents.COMPLETED, trip, new TripEvents.TripCompleted(trip, rider, UUID.randomUUID(), "blr", fare, "INR",
                Instant.now()));
    }

    private void cancelled(UUID trip, String fee) {
        publish(UUID.randomUUID(), TripEvents.CANCELLED, trip, new TripEvents.TripCancelled(trip, rider, UUID.randomUUID(), "blr",
                "RIDER", null, "DRIVER_ASSIGNED", Instant.now(), fee, fee == null ? null : "INR"));
    }

    private String status(UUID trip) {
        return jdbc.sql("SELECT status FROM payments WHERE trip_id = ?").param(trip).query(String.class).optional().orElse("NONE");
    }

    private void awaitStatus(UUID trip, String expected) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100)).until(() -> status(trip).equals(expected));
    }

    private PspLedger.Authorization hold(UUID trip) {
        return LEDGER.authorizations().stream().filter(a -> a.reference().equals(trip.toString())).findFirst().orElseThrow();
    }

    private long holdsFor(UUID trip) {
        return LEDGER.authorizations().stream().filter(a -> a.reference().equals(trip.toString())).count();
    }

    private List<String> paymentEventTypes(UUID trip, int expected) {
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "payments-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<String> types = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.PAYMENT_EVENTS));
            long deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline && types.size() < expected + 1) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(300))) {
                    if (trip.toString().equals(r.key())) {
                        types.add(JSON.readTree(r.value()).path("eventType").asString());
                    }
                }
                if (types.size() >= expected && System.currentTimeMillis() > deadline - 7_000) {
                    break;   // waited ~3 s beyond the expected count for duplicates
                }
            }
        }
        return types;
    }

    private List<String> attempts(UUID trip) {
        return jdbc.sql("SELECT operation || ' ' || kind || ' ' || outcome FROM payment_attempts WHERE trip_id = ? ORDER BY id")
                .param(trip).query(String.class).list();
    }

    // ------------------------------------------------------------------ tests

    @Test
    void holdsAtRequestAndCapturesTheFinalFareExactlyOnceDespiteRedelivery() {
        UUID trip = requested("100.00");
        awaitStatus(trip, "AUTHORIZED");
        assertThat(hold(trip).amount()).as("estimate + 20%").isEqualByComparingTo("120.00");

        UUID completedEvent = UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            completed(completedEvent, trip, "95.00");   // at-least-once delivery: the same event three times
        }
        awaitStatus(trip, "CAPTURED");
        completed(completedEvent, trip, "95.00");

        assertThat(hold(trip).captured()).isEqualByComparingTo("95.00");
        assertThat(hold(trip).captureExecutions()).isEqualTo(1);
        assertThat(paymentEventTypes(trip, 2)).containsExactly("PaymentAuthorized", "PaymentCaptured");
        assertThat(attempts(trip)).containsExactly("AUTHORIZE EXECUTE SUCCEEDED", "CAPTURE EXECUTE SUCCEEDED");
    }

    @Test
    void aCaptureThatSucceededButTimedOutIsReconciledNotRepeated() {
        UUID trip = requested("100.00");
        awaitStatus(trip, "AUTHORIZED");
        LEDGER.script(List.of(PspLedger.Scripted.TIMEOUT_AFTER_SUCCESS));

        completed(UUID.randomUUID(), trip, "88.00");
        awaitStatus(trip, "CAPTURED");

        assertThat(attempts(trip)).containsExactly("AUTHORIZE EXECUTE SUCCEEDED", "CAPTURE EXECUTE UNKNOWN", "CAPTURE RECONCILE SUCCEEDED");
        assertThat(hold(trip).captureExecutions()).as("the provider charged once").isEqualTo(1);
        assertThat(hold(trip).captured()).isEqualByComparingTo("88.00");
        assertThat(jdbc.sql("SELECT captured_amount FROM payments WHERE trip_id = ?").param(trip).query(BigDecimal.class).single())
                .isEqualByComparingTo("88.00");
    }

    @Test
    void anAuthorizationThatSucceededButTimedOutIsNotHeldTwice() {
        LEDGER.script(List.of(PspLedger.Scripted.TIMEOUT_AFTER_SUCCESS));
        UUID trip = requested("100.00");
        awaitStatus(trip, "AUTHORIZED");
        assertThat(holdsFor(trip)).isEqualTo(1);
        assertThat(attempts(trip)).containsExactly("AUTHORIZE EXECUTE UNKNOWN", "AUTHORIZE RECONCILE SUCCEEDED");
    }

    @Test
    void aDeclinedHoldFailsThePaymentAndTellsTheTrip() {
        LEDGER.script(List.of(PspLedger.Scripted.DECLINE));
        UUID trip = requested("100.00");
        awaitStatus(trip, "DECLINED");
        assertThat(paymentEventTypes(trip, 1)).containsExactly("PaymentFailed");
        assertThat(holdsFor(trip)).isZero();
    }

    @Test
    void cancellationsReleaseTheHoldOrChargeTheFee() {
        UUID free = requested("100.00");
        UUID late = requested("100.00");
        awaitStatus(free, "AUTHORIZED");
        awaitStatus(late, "AUTHORIZED");

        cancelled(free, null);
        cancelled(late, "50.00");

        awaitStatus(free, "VOIDED");
        awaitStatus(late, "CAPTURED");
        assertThat(hold(free).status()).isEqualTo(PspLedger.AuthStatus.VOIDED);
        assertThat(hold(late).captured()).isEqualByComparingTo("50.00");
    }

    @Test
    void aProviderOutageIsRiddenOutWithBackoff() throws InterruptedException {
        LEDGER.setFaults(new Faults(0, 1.0, 0, 0, 3_000));   // every request: 503
        UUID trip = requested("100.00");
        await().atMost(Duration.ofSeconds(15)).until(() -> attempts(trip).size() >= 2);
        assertThat(status(trip)).isEqualTo("AUTH_PENDING");
        LEDGER.setFaults(new Faults(0, 0, 0, 0, 3_000));
        awaitStatus(trip, "AUTHORIZED");
        assertThat(attempts(trip)).allMatch(a -> a.startsWith("AUTHORIZE EXECUTE")).last().isEqualTo("AUTHORIZE EXECUTE SUCCEEDED");
        assertThat(attempts(trip).subList(0, attempts(trip).size() - 1)).allMatch(a -> a.endsWith("NOTEXECUTED"));
    }

    @Test
    void competingWorkersNeverCallTheProviderTwiceForOneOperation() throws Exception {
        List<UUID> trips = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            trips.add(requested("100.00"));
        }
        List<PaymentProcessor> workers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            workers.add(new PaymentProcessor(payments, psp, publisher, tx, Clock.systemUTC(), Duration.ofSeconds(6), 5, 8));
        }
        HttpTestClient.runConcurrently(4, i -> {
            for (int round = 0; round < 50; round++) {
                workers.get(i).runOnce();
            }
            return null;
        });
        trips.forEach(t -> awaitStatus(t, "AUTHORIZED"));
        for (UUID trip : trips) {
            assertThat(attempts(trip)).as("exactly one call, by exactly one worker").containsExactly("AUTHORIZE EXECUTE SUCCEEDED");
            assertThat(holdsFor(trip)).isEqualTo(1);
        }
    }

    @Test
    void ridersSeeTheirOwnPaymentAndOperatorsSeeAny() {
        UUID trip = requested("100.00");
        awaitStatus(trip, "AUTHORIZED");
        HttpTestClient http = new HttpTestClient(port);
        var mine = http.get("/api/v1/payments/" + trip, TOKENS.token(rider, "RIDER"));
        assertThat(mine.status()).isEqualTo(200);
        assertThat(mine.text("status")).isEqualTo("AUTHORIZED");
        assertThat(mine.text("authorized")).isEqualTo("120.00");
        assertThat(http.get("/api/v1/payments/" + trip, TOKENS.token(UUID.randomUUID(), "RIDER")).status()).isEqualTo(404);
        assertThat(http.get("/api/v1/payments/" + trip, TOKENS.token(UUID.randomUUID(), "OPERATOR")).status()).isEqualTo(200);
        assertThat(http.get("/api/v1/payments/" + trip, TOKENS.token(UUID.randomUUID(), "DRIVER")).status()).isEqualTo(403);
    }

    @Test
    void malformedTripEventsAreDeadLetteredAndDoNotBlockTheStream() {
        UUID trip = UUID.randomUUID();
        kafka.send(Topics.TRIP_EVENTS, trip.toString(), "{ not json");
        UUID next = requested("60.00");
        awaitStatus(next, "AUTHORIZED");   // the poison record went to the DLT; the partition moved on
    }
}
