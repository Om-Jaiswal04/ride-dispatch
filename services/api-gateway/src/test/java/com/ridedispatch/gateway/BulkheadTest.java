package com.ridedispatch.gateway;

import static com.ridedispatch.common.test.HttpTestClient.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** With the per-service connection pool exhausted, extra requests fail fast with 503 instead of piling up. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.gateway.server.webflux.httpclient.pool.max-connections=1",
        "spring.cloud.gateway.server.webflux.httpclient.pool.acquire-timeout=300",
        "spring.cloud.gateway.server.webflux.httpclient.response-timeout=10s"})
class BulkheadTest {

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final StubBackend TRIP_SERVICE = new StubBackend("trip-service");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rd.services.user-service-url", TRIP_SERVICE::url);
        registry.add("rd.services.trip-service-url", TRIP_SERVICE::url);
        registry.add("rd.services.location-service-url", TRIP_SERVICE::url);
        registry.add("rd.services.dispatch-service-url", TRIP_SERVICE::url);
        registry.add("rd.services.pricing-service-url", TRIP_SERVICE::url);
        registry.add("rd.services.payment-service-url", TRIP_SERVICE::url);
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @AfterAll
    static void stop() {
        JWKS.close();
        TRIP_SERVICE.close();
    }

    @LocalServerPort
    private int port;

    @Test
    void requestsBeyondThePoolAreShedWith503() throws Exception {
        HttpTestClient http = new HttpTestClient(port);
        String token = TOKENS.token(UUID.randomUUID(), "RIDER");

        List<Response> results = runConcurrently(3, i -> http.get("/api/v1/rides/slow", token));

        assertThat(results).filteredOn(r -> r.status() == 200).as("one request holds the only connection").hasSize(1);
        assertThat(results).filteredOn(r -> r.status() == 503).hasSize(2)
                .allSatisfy(r -> assertThat(r.text("code")).isEqualTo("SERVICE_UNAVAILABLE"));
    }
}
