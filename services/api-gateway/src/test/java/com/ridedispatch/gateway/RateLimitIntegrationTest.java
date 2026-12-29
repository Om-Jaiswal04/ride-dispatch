package com.ridedispatch.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.RedisContainerConfig;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Per-rider limits on ride requests and quotes, per-address limits on login/signup — token buckets in real Redis. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rd.rate-limits.rides.per-second=1", "rd.rate-limits.rides.burst=3",
        "rd.rate-limits.auth.per-second=1", "rd.rate-limits.auth.burst=2"})
@Import(RedisContainerConfig.class)
class RateLimitIntegrationTest {

    private static final TestJwtIssuer TOKENS = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(TOKENS);
    private static final StubBackend BACKEND = new StubBackend("backend");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        for (String service : new String[] {"user", "trip", "location", "dispatch", "pricing", "payment"}) {
            registry.add("rd.services." + service + "-service-url", BACKEND::url);
        }
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
    }

    @AfterAll
    static void stop() {
        JWKS.close();
        BACKEND.close();
    }

    @LocalServerPort
    int port;

    @Test
    void aRiderGetsABurstOfRideRequestsThen429WhileOthersAreUnaffected() {
        HttpTestClient http = new HttpTestClient(port);
        String rider = TOKENS.token(UUID.randomUUID(), "RIDER");
        for (int i = 0; i < 3; i++) {
            assertThat(http.post("/api/v1/rides", Map.of("quote", "q"), rider).status()).as("within the burst").isEqualTo(200);
        }
        HttpTestClient.Response limited = http.post("/api/v1/rides", Map.of("quote", "q"), rider);
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.header("X-RateLimit-Remaining")).isEqualTo("0");

        assertThat(http.post("/api/v1/rides", Map.of("quote", "q"), TOKENS.token(UUID.randomUUID(), "RIDER")).status())
                .as("another rider has their own bucket").isEqualTo(200);
        for (int i = 0; i < 10; i++) {
            assertThat(http.get("/api/v1/rides/" + UUID.randomUUID(), rider).status()).as("reads are not limited").isEqualTo(200);
        }
    }

    @Test
    void loginAttemptsAreLimitedPerClientAddress() {
        HttpTestClient http = new HttpTestClient(port);
        Map<String, Object> body = Map.of("email", "a@b.co", "password", "x");
        assertThat(http.post("/api/v1/auth/login", body, null).status()).isEqualTo(200);
        assertThat(http.post("/api/v1/auth/login", body, null).status()).isEqualTo(200);
        assertThat(http.post("/api/v1/auth/login", body, null).status()).as("third within a second").isEqualTo(429);
        assertThat(http.get("/.well-known/jwks.json", null).status()).as("other public routes are not limited").isEqualTo(200);
    }
}
