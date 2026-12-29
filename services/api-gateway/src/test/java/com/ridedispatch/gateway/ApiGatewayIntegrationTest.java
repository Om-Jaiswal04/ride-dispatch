package com.ridedispatch.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Real gateway on a random port, real HTTP to stub services, real JWKS fetch. No Docker needed. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.gateway.server.webflux.httpclient.response-timeout=1s")
class ApiGatewayIntegrationTest {

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final StubBackend USER_SERVICE = new StubBackend("user-service");
    private static final StubBackend TRIP_SERVICE = new StubBackend("trip-service");
    private static final StubBackend LOCATION_SERVICE = new StubBackend("location-service");
    private static final StubBackend DISPATCH_SERVICE = new StubBackend("dispatch-service");
    private static final StubBackend PRICING_SERVICE = new StubBackend("pricing-service");
    private static final StubBackend PAYMENT_SERVICE = new StubBackend("payment-service");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rd.services.user-service-url", USER_SERVICE::url);
        registry.add("rd.services.trip-service-url", TRIP_SERVICE::url);
        registry.add("rd.services.location-service-url", LOCATION_SERVICE::url);
        registry.add("rd.services.dispatch-service-url", DISPATCH_SERVICE::url);
        registry.add("rd.services.pricing-service-url", PRICING_SERVICE::url);
        registry.add("rd.services.payment-service-url", PAYMENT_SERVICE::url);
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @AfterAll
    static void stop() {
        JWKS.close();
        USER_SERVICE.close();
        TRIP_SERVICE.close();
        LOCATION_SERVICE.close();
        DISPATCH_SERVICE.close();
        PRICING_SERVICE.close();
        PAYMENT_SERVICE.close();
    }

    @LocalServerPort
    private int port;

    private HttpTestClient http;

    @BeforeEach
    void setUp() {
        http = new HttpTestClient(port);
        USER_SERVICE.reset();
        TRIP_SERVICE.reset();
    }

    @Test
    void authRoutesAreForwardedWithoutAToken() {
        Response r = http.post("/api/v1/auth/login", Map.of("email", "a@b.co", "password", "x"), null);

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.text("backend")).isEqualTo("user-service");
        assertThat(USER_SERVICE.received()).singleElement().satisfies(req -> {
            assertThat(req.method()).isEqualTo("POST");
            assertThat(req.path()).isEqualTo("/api/v1/auth/login");
            assertThat(req.body()).contains("a@b.co");
        });
    }

    @Test
    void jwksIsPublicAndServedByUserService() {
        assertThat(http.get("/.well-known/jwks.json", null).text("backend")).isEqualTo("user-service");
    }

    @Test
    void protectedRoutesWithoutATokenStopAtTheGateway() {
        Response r = http.get("/api/v1/rides/123", null);

        assertThat(r.status()).isEqualTo(401);
        assertThat(r.header("Content-Type")).startsWith("application/problem+json");
        assertThat(r.header("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(r.text("code")).isEqualTo("UNAUTHORIZED");
        assertThat(r.text("instance")).isEqualTo("/api/v1/rides/123");
        assertThat(TRIP_SERVICE.received()).as("rejected before reaching the service").isEmpty();
    }

    @Test
    void validTokensAreForwardedWithTheAuthorizationHeaderIntact() {
        String token = TOKENS.token(UUID.randomUUID(), "RIDER");

        Response r = http.post("/api/v1/rides", Map.of("vehicleType", "ECONOMY"), token, Map.of("Idempotency-Key", "abcdefgh-1"));

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.text("backend")).isEqualTo("trip-service");
        StubBackend.Received req = TRIP_SERVICE.received().getFirst();
        assertThat(req.header("Authorization")).isEqualTo("Bearer " + token);
        assertThat(req.header("Idempotency-Key")).isEqualTo("abcdefgh-1");
        assertThat(req.header("X-Forwarded-For")).isNotBlank();
        assertThat(req.header("X-Forwarded-Host")).isNotBlank();
    }

    @Test
    void historyRouteGoesToTripService() {
        Response r = http.get("/api/v1/riders/me/rides?limit=5", TOKENS.token(UUID.randomUUID(), "RIDER"));
        assertThat(r.text("backend")).isEqualTo("trip-service");
        assertThat(TRIP_SERVICE.received().getFirst().path()).isEqualTo("/api/v1/riders/me/rides");
    }

    @Test
    void driverRoutesGoToLocationService() {
        String token = TOKENS.token(UUID.randomUUID(), "DRIVER");
        assertThat(http.put("/api/v1/drivers/me/availability", Map.of("status", "OFFLINE"), token).text("backend"))
                .isEqualTo("location-service");
        assertThat(http.get("/api/v1/drivers/nearby?lat=12.9&lng=77.6", token).text("backend")).isEqualTo("location-service");
        assertThat(http.get("/api/v1/drivers/nearby", null).status()).as("still needs a token").isEqualTo(401);
    }

    @Test
    void offerRoutesGoToDispatchServiceAndInternalRoutesDoNotExist() {
        String token = TOKENS.token(UUID.randomUUID(), "DRIVER");
        assertThat(http.post("/api/v1/offers/" + UUID.randomUUID() + "/accept", null, token).text("backend"))
                .isEqualTo("dispatch-service");
        Response internal = http.post("/internal/v1/trips/" + UUID.randomUUID() + "/assignment",
                Map.of("driverId", UUID.randomUUID().toString()), TOKENS.token(UUID.randomUUID(), "DISPATCHER"));
        assertThat(internal.status()).as("service-to-service API is not exposed").isEqualTo(404);
        assertThat(TRIP_SERVICE.received()).isEmpty();
    }

    @Test
    void invalidTokensNeverReachServices() {
        List<String> bad = List.of(
                "garbage",
                new TestJwtIssuer().token(UUID.randomUUID(), "RIDER"),                                   // unknown key
                TOKENS.token(UUID.randomUUID(), c -> c.audience(List.of("other-api"))),                   // wrong audience
                TOKENS.token(UUID.randomUUID(), c -> c.issuedAt(Instant.now().minusSeconds(7200))
                        .notBefore(Instant.now().minusSeconds(7200)).expiresAt(Instant.now().minusSeconds(3600)))); // expired
        for (String token : bad) {
            assertThat(http.get("/api/v1/rides/123", token).status()).isEqualTo(401);
        }
        assertThat(TRIP_SERVICE.received()).isEmpty();
    }

    @Test
    void serviceErrorResponsesPassThroughUnchanged() {
        Response r = http.get("/api/v1/rides/conflict", TOKENS.token(UUID.randomUUID(), "RIDER"));
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.text("code")).isEqualTo("RIDE_ALREADY_ACTIVE");
        assertThat(r.text("detail")).isEqualTo("from backend");
    }

    @Test
    void unknownRoutesAre404ProblemDetails() {
        Response r = http.get("/api/v1/nope", TOKENS.token(UUID.randomUUID(), "RIDER"));
        assertThat(r.status()).isEqualTo(404);
        assertThat(r.header("Content-Type")).startsWith("application/problem+json");
        assertThat(r.text("code")).isEqualTo("NOT_FOUND");
    }

    @Test
    void slowServicesProduce504() {
        Response r = http.get("/api/v1/rides/slow", TOKENS.token(UUID.randomUUID(), "RIDER"));
        assertThat(r.status()).isEqualTo(504);
        assertThat(r.text("code")).isEqualTo("GATEWAY_TIMEOUT");
    }

    @Test
    void theOpsMapIsAPublicStaticPageButItsDataNeedsAToken() {
        Response page = http.get("/ops/map.html", null);
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.header("Content-Type")).startsWith("text/html");
        assertThat(page.raw().body()).contains("leaflet@1.9.4/dist/leaflet.js").contains("integrity=\"sha256-");
        assertThat(http.get("/ops/map.js", null).status()).isEqualTo(200);
        assertThat(http.get("/ops/map.css", null).status()).isEqualTo(200);

        assertThat(http.get("/api/v1/ops/drivers?city=blr", null).status()).isEqualTo(401);
        Response data = http.get("/api/v1/ops/drivers?city=blr", TOKENS.token(UUID.randomUUID(), "OPERATOR"));
        assertThat(data.text("backend")).isEqualTo("location-service");
        assertThat(LOCATION_SERVICE.received().getLast().path()).isEqualTo("/api/v1/ops/drivers");
    }

    @Test
    void quotesGoToPricingServiceAndNeedAToken() {
        assertThat(http.post("/api/v1/quotes", Map.of("vehicleType", "ECONOMY"), null).status()).isEqualTo(401);
        Response r = http.post("/api/v1/quotes", Map.of("vehicleType", "ECONOMY"), TOKENS.token(UUID.randomUUID(), "RIDER"));
        assertThat(r.text("backend")).isEqualTo("pricing-service");
        assertThat(PRICING_SERVICE.received().getLast().path()).isEqualTo("/api/v1/quotes");
    }

    @Test
    void paymentReadsGoToPaymentService() {
        Response r = http.get("/api/v1/payments/" + UUID.randomUUID(), TOKENS.token(UUID.randomUUID(), "RIDER"));
        assertThat(r.text("backend")).isEqualTo("payment-service");
        assertThat(http.get("/api/v1/payments/x", null).status()).isEqualTo(401);
    }

    @Test
    void operationalEndpointsArePublic() {
        assertThat(http.get("/actuator/health", null).status()).isEqualTo(200);
    }

    static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
