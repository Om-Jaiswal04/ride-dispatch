package com.ridedispatch.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.ridedispatch.common.events.DriverLocationPing;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.KafkaContainerConfig;
import java.net.URI;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "rd.realtime.idle-timeout=4s")
@Import({KafkaContainerConfig.class, RealtimeGatewayIntegrationTest.Topics_.class})
class RealtimeGatewayIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Topics_ {
        @Bean
        NewTopic pings() {
            return new NewTopic(Topics.DRIVER_LOCATION, 3, (short) 1);
        }

        @Bean
        NewTopic tripEvents() {
            return new NewTopic(Topics.TRIP_EVENTS, 3, (short) 1);
        }

        @Bean
        NewTopic notifications() {
            return new NewTopic(Topics.NOTIFICATIONS, 3, (short) 1);
        }
    }

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @DynamicPropertySource
    static void jwks(DynamicPropertyRegistry registry) {
        registry.add("rd.realtime.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @AfterAll
    static void stop() {
        JWKS.close();
    }

    @LocalServerPort
    private int port;

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Autowired
    private org.springframework.kafka.core.KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private org.springframework.kafka.config.KafkaListenerEndpointRegistry listeners;

    private final List<TestSocket> sockets = new ArrayList<>();
    private KafkaConsumer<String, String> consumer;
    private UUID driver;

    @BeforeEach
    void setUp() {
        driver = UUID.randomUUID();
        Properties props = new Properties();
        props.putAll(kafkaAdmin.getConfigurationProperties());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of(Topics.DRIVER_LOCATION));
    }

    @AfterEach
    void tearDown() {
        sockets.forEach(TestSocket::close);
        consumer.close();
    }

    private URI uri(String query) {
        return URI.create("ws://localhost:" + port + "/ws/driver" + (query == null ? "" : "?" + query));
    }

    private TestSocket connect(String token) {
        TestSocket socket = TestSocket.connect(uri(null), token);
        sockets.add(socket);
        return socket;
    }

    private static String driverToken(UUID id) {
        return TOKENS.token(id, "DRIVER");
    }

    private static String loc(double lat, double lng) {
        return "{\"type\":\"LOC\",\"lat\":" + lat + ",\"lng\":" + lng + ",\"heading\":90,\"speed\":8.5,\"ts\":"
                + Instant.now().toEpochMilli() + "}";
    }

    /** Pings for {@code driver} that reached Kafka within {@code window}. */
    private List<ConsumerRecord<String, String>> pingsFor(UUID id, Duration window) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        long deadline = System.currentTimeMillis() + window.toMillis();
        while (System.currentTimeMillis() < deadline) {
            for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(200))) {
                if (id.toString().equals(r.key())) {
                    found.add(r);
                }
            }
        }
        return found;
    }

    // ------------------------------------------------------------------ authentication

    @Test
    void handshakeRequiresAValidDriverToken() {
        assertHandshakeStatus(null, null, 401);
        assertHandshakeStatus(TOKENS.token(UUID.randomUUID(), "RIDER"), null, 403);
        assertHandshakeStatus(new TestJwtIssuer().token(UUID.randomUUID(), "DRIVER"), null, 401);   // unknown key
    }

    private void assertHandshakeStatus(String token, String query, int status) {
        assertThatThrownBy(() -> TestSocket.connect(uri(query), token))
                .isInstanceOf(CompletionException.class)
                .cause().isInstanceOf(WebSocketHandshakeException.class)
                .satisfies(e -> assertThat(((WebSocketHandshakeException) e).getResponse().statusCode()).isEqualTo(status));
    }

    @Test
    void browsersMayPassTheTokenAsAQueryParameter() throws Exception {
        TestSocket socket = TestSocket.connect(uri("access_token=" + driverToken(driver)), null);
        sockets.add(socket);
        socket.send(loc(12.97, 77.59));
        assertThat(pingsFor(driver, Duration.ofSeconds(5))).hasSize(1);
    }

    // ------------------------------------------------------------------ publishing

    @Test
    void pingsArePublishedKeyedByDriverWithServerReceiveTime() {
        Instant before = Instant.now();
        connect(driverToken(driver)).send(loc(12.9756, 77.6066));

        List<ConsumerRecord<String, String>> records = pingsFor(driver, Duration.ofSeconds(5));
        assertThat(records).hasSize(1);
        DriverLocationPing ping = JSON.readValue(records.getFirst().value(), DriverLocationPing.class);
        assertThat(ping.driverId()).as("from the token, never from the message").isEqualTo(driver);
        assertThat(ping.lat()).isEqualTo(12.9756);
        assertThat(ping.heading()).isEqualTo(90.0);
        assertThat(ping.receivedAt()).isBetween(before.minusMillis(1), Instant.now());
        assertThat(new String(records.getFirst().headers().lastHeader("rd-event-type").value())).isEqualTo("DriverLocationPing");
    }

    @Test
    void floodsAreThrottledPerConnection() {
        TestSocket socket = connect(driverToken(driver));
        for (int i = 0; i < 5; i++) {
            socket.send(loc(12.97 + i * 0.001, 77.59));
        }
        assertThat(pingsFor(driver, Duration.ofSeconds(3))).as("one per second at most").hasSize(1);
    }

    // ------------------------------------------------------------------ push

    @Test
    void notificationsArePushedToTheRightDriversSocket() throws Exception {
        for (var container : listeners.getListenerContainers()) {
            org.springframework.kafka.test.utils.ContainerTestUtils.waitForAssignment(container, 3);
        }
        TestSocket mine = connect(driverToken(driver));
        UUID other = UUID.randomUUID();
        TestSocket theirs = connect(driverToken(other));
        await().atMost(Duration.ofSeconds(5)).until(() -> new HttpTestClient(port).get("/actuator/prometheus", null).raw().body()
                .matches("(?s).*rd_ws_connections\\{[^}]*\\} [2-9].*"));

        String offerId = UUID.randomUUID().toString();
        kafkaTemplate.send(Topics.NOTIFICATIONS, driver.toString(), JSON.writeValueAsString(new com.ridedispatch.common.events.Notification(
                driver, java.util.Map.of("type", "OFFER", "offerId", offerId)))).get();

        String pushed = mine.nextMessage();
        assertThat(pushed).contains("\"type\":\"OFFER\"").contains(offerId).doesNotContain("userId");
        assertThat(theirs.messages.poll(1, java.util.concurrent.TimeUnit.SECONDS)).as("not someone else's").isNull();
    }

    // ------------------------------------------------------------------ riders

    private TestSocket connectRider(UUID rider) {
        TestSocket socket = TestSocket.connect(URI.create("ws://localhost:" + port + "/ws/rider"), TOKENS.token(rider, "RIDER"));
        sockets.add(socket);
        return socket;
    }

    private void awaitListenersAndConnections(int connections) {
        for (var container : listeners.getListenerContainers()) {
            org.springframework.kafka.test.utils.ContainerTestUtils.waitForAssignment(container, 3);
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> new HttpTestClient(port).get("/actuator/prometheus", null).raw().body()
                .lines().filter(l -> l.startsWith("rd_ws_connections{"))
                .mapToDouble(l -> Double.parseDouble(l.substring(l.lastIndexOf(' ') + 1))).sum() >= connections);
    }

    @Test
    void theRiderSocketIsForRidersOnly() {
        URI rider = URI.create("ws://localhost:" + port + "/ws/rider");
        assertThatThrownBy(() -> TestSocket.connect(rider, driverToken(driver)))
                .cause().isInstanceOf(WebSocketHandshakeException.class)
                .satisfies(e -> assertThat(((WebSocketHandshakeException) e).getResponse().statusCode()).isEqualTo(403));
        assertThatThrownBy(() -> TestSocket.connect(rider, null))
                .cause().isInstanceOf(WebSocketHandshakeException.class)
                .satisfies(e -> assertThat(((WebSocketHandshakeException) e).getResponse().statusCode()).isEqualTo(401));
    }

    @Test
    void ridersKeepTheSocketOpenWithPingsAndMaySendNothingElse() throws Exception {
        TestSocket socket = connectRider(UUID.randomUUID());
        for (int i = 0; i < 6; i++) {   // 6 s of PINGs, past the 4 s idle timeout
            socket.send("{\"type\":\"PING\"}");
            assertThat(socket.nextMessage()).isEqualTo("{\"type\":\"PONG\"}");
            Thread.sleep(1_000);
        }
        assertThat(socket.closeCode).as("still open").isNotDone();

        socket.send(loc(12.97, 77.59));
        assertThat(socket.nextMessage()).contains("UNSUPPORTED_TYPE");
        assertThat(socket.awaitClose(Duration.ofSeconds(8))).as("idle once the PINGs stop").isEqualTo(4002);
    }

    @Test
    void driversMayPingToo() throws Exception {
        TestSocket socket = connect(driverToken(driver));
        socket.send("{\"type\":\"PING\"}");
        assertThat(socket.nextMessage()).isEqualTo("{\"type\":\"PONG\"}");
        assertThat(pingsFor(driver, Duration.ofSeconds(1))).as("a PING is not a location").isEmpty();
    }

    @Test
    void tripStatusChangesArePushedToTheRiderAndTheDriver() throws Exception {
        UUID rider = UUID.randomUUID();
        TestSocket riderSocket = connectRider(rider);
        TestSocket driverSocket = connect(driverToken(driver));
        TestSocket bystander = connectRider(UUID.randomUUID());
        awaitListenersAndConnections(3);

        UUID trip = UUID.randomUUID();
        var started = new com.ridedispatch.common.events.TripEvents.TripStarted(trip, rider, driver, "blr", Instant.now());
        kafkaTemplate.send(Topics.TRIP_EVENTS, trip.toString(), JSON.writeValueAsString(com.ridedispatch.common.events.EventEnvelope.create(
                "TripStarted", 1, trip.toString(), "trip-service", started, java.time.Clock.systemUTC()))).get();

        for (TestSocket socket : List.of(riderSocket, driverSocket)) {
            tools.jackson.databind.JsonNode update = JSON.readTree(socket.nextMessage());
            assertThat(update.path("type").asString()).isEqualTo("TRIP_UPDATE");
            assertThat(update.path("tripId").asString()).isEqualTo(trip.toString());
            assertThat(update.path("status").asString()).isEqualTo("IN_PROGRESS");
        }
        assertThat(bystander.messages.poll(1, java.util.concurrent.TimeUnit.SECONDS)).isNull();
    }

    @Test
    void theAssignedDriversPositionReachesTheRider() throws Exception {
        UUID rider = UUID.randomUUID();
        TestSocket socket = connectRider(rider);
        awaitListenersAndConnections(1);

        kafkaTemplate.send(Topics.NOTIFICATIONS, rider.toString(), JSON.writeValueAsString(new com.ridedispatch.common.events.Notification(
                rider, java.util.Map.of("type", "DRIVER_LOCATION", "lat", 12.98, "lng", 77.61)))).get();

        assertThat(socket.nextMessage()).contains("\"type\":\"DRIVER_LOCATION\"").contains("12.98");
    }

    // ------------------------------------------------------------------ protection

    @Test
    void invalidMessagesGetErrorFramesAndRepeatedAbuseClosesTheSocket() throws Exception {
        TestSocket socket = connect(driverToken(driver));

        socket.send("not json");
        assertThat(socket.nextMessage()).contains("\"type\":\"ERROR\"").contains("INVALID_MESSAGE");
        socket.send("{\"type\":\"CHAT\",\"text\":\"hi\"}");
        assertThat(socket.nextMessage()).contains("UNSUPPORTED_TYPE");
        socket.send("{\"type\":\"LOC\",\"lat\":95,\"lng\":77}");
        assertThat(socket.nextMessage()).contains("INVALID_MESSAGE");

        for (int i = 0; i < 7; i++) {
            socket.send("garbage " + i);
        }
        assertThat(socket.awaitClose(Duration.ofSeconds(5))).isEqualTo(1008);
        assertThat(pingsFor(driver, Duration.ofSeconds(1))).isEmpty();
    }

    @Test
    void oversizedFramesCloseTheConnection() throws Exception {
        TestSocket socket = connect(driverToken(driver));
        socket.send("{\"type\":\"LOC\",\"pad\":\"" + "x".repeat(5_000) + "\"}");
        assertThat(socket.awaitClose(Duration.ofSeconds(5))).isEqualTo(1009);
    }

    @Test
    void theSocketClosesWhenTheAccessTokenExpires() throws Exception {
        Instant now = Instant.now();
        String shortLived = TOKENS.token(driver, c -> c.claim("roles", List.of("DRIVER"))
                .issuedAt(now).notBefore(now).expiresAt(now.plusSeconds(2)));
        TestSocket socket = connect(shortLived);
        assertThat(socket.awaitClose(Duration.ofSeconds(6))).isEqualTo(4001);
    }

    @Test
    void idleConnectionsAreClosed() throws Exception {
        TestSocket socket = connect(driverToken(driver));
        assertThat(socket.awaitClose(Duration.ofSeconds(8))).isEqualTo(4002);
    }

    @Test
    void everyIdleConnectionGetsTheIdleCloseCode() throws Exception {
        List<TestSocket> idle = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            idle.add(connect(driverToken(UUID.randomUUID())));
            idle.add(connectRider(UUID.randomUUID()));
        }
        for (TestSocket socket : idle) {
            assertThat(socket.awaitClose(Duration.ofSeconds(10))).as("4002, never a bare close (1005)").isEqualTo(4002);
        }
    }

    @Test
    void connectionsAreCountedInMetrics() {
        connect(driverToken(driver));
        HttpTestClient http = new HttpTestClient(port);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertThat(http.get("/actuator/prometheus", null).raw().body()).containsPattern("rd_ws_connections\\{[^}]*\\} [1-9]"));
        assertThat(http.get("/actuator/health", null).status()).isEqualTo(200);
        assertThat(http.get("/ws/admin", null).status()).as("unknown endpoints are closed").isIn(401, 403);
    }
}
