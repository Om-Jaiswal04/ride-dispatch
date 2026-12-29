package com.ridedispatch.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Trip-service is not running at all: the gateway must answer 503 quickly, as a Problem Details response. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ServiceDownTest {

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final int CLOSED_PORT = ApiGatewayIntegrationTest.freePort();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rd.services.user-service-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
        registry.add("rd.services.trip-service-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
        registry.add("rd.services.location-service-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
        registry.add("rd.services.dispatch-service-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
        registry.add("rd.services.pricing-service-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
        registry.add("rd.services.payment-service-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @AfterAll
    static void stop() {
        JWKS.close();
    }

    @LocalServerPort
    private int port;

    @Test
    void unreachableServiceIs503() {
        long start = System.nanoTime();
        Response r = new HttpTestClient(port).get("/api/v1/rides/1", TOKENS.token(UUID.randomUUID(), "RIDER"));
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertThat(r.status()).isEqualTo(503);
        assertThat(r.header("Content-Type")).startsWith("application/problem+json");
        assertThat(r.text("code")).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(millis).as("connection refused is immediate; no long hang").isLessThan(2_000);
    }
}
