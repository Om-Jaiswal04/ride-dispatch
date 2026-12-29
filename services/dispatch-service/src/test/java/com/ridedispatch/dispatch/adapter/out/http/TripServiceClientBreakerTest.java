package com.ridedispatch.dispatch.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.dispatch.application.TripCommands.Result;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The breaker on dispatch → trip-service, against a real HTTP stub whose answers the test controls. */
class TripServiceClientBreakerTest {

    private HttpServer server;
    private final AtomicInteger commandCalls = new AtomicInteger();
    private volatile int status = 503;
    private TripServiceClient client;
    private CircuitBreaker breaker;
    private final AtomicInteger notPermitted = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> respond(ex, 200, "{\"access_token\":\"t\",\"expires_in\":3600}"));
        server.createContext("/internal", ex -> {
            commandCalls.incrementAndGet();
            respond(ex, status, status == 409 ? "{\"code\":\"DRIVER_BUSY\"}" : "{}");
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        HttpClient http = HttpClient.newHttpClient();
        breaker = CircuitBreaker.of("trip-service", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED).slidingWindowSize(4).minimumNumberOfCalls(4)
                .failureRateThreshold(50).waitDurationInOpenState(Duration.ofMillis(400)).permittedNumberOfCallsInHalfOpenState(1)
                .build());
        breaker.getEventPublisher().onCallNotPermitted(e -> notPermitted.incrementAndGet());
        client = new TripServiceClient(http, base, new ServiceTokenProvider(http, base.resolve("/token"), "d", "s",
                JsonMapper.builder().build(), Clock.systemUTC()), JsonMapper.builder().build(), Duration.ofSeconds(2), breaker);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, bytes.length);
        try (var out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void repeatedFailuresOpenTheBreakerAndCallsStopReachingTripService() throws InterruptedException {
        assertThat(client.assign(UUID.randomUUID(), UUID.randomUUID())).isEqualTo(Result.UNAVAILABLE);   // 3 attempts, all 503
        assertThat(client.assign(UUID.randomUUID(), UUID.randomUUID())).isEqualTo(Result.UNAVAILABLE);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsWhenOpened = commandCalls.get();
        assertThat(callsWhenOpened).as("opened after the 4th failed call").isEqualTo(4);

        long started = System.nanoTime();
        assertThat(client.assign(UUID.randomUUID(), UUID.randomUUID())).isEqualTo(Result.UNAVAILABLE);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).as("fails fast: no retries, no backoff").isLessThan(Duration.ofMillis(50));
        assertThat(commandCalls.get()).as("nothing reached trip-service").isEqualTo(callsWhenOpened);
        assertThat(notPermitted.get()).isPositive();

        status = 200;
        Thread.sleep(450);
        assertThat(client.assign(UUID.randomUUID(), UUID.randomUUID())).as("half-open trial succeeds").isEqualTo(Result.OK);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void businessAnswersAreNotFailures() {
        status = 409;
        for (int i = 0; i < 10; i++) {
            assertThat(client.assign(UUID.randomUUID(), UUID.randomUUID())).isEqualTo(Result.DRIVER_BUSY);
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        status = 404;
        assertThat(client.noDriverFound(UUID.randomUUID())).isEqualTo(Result.REJECTED);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void anUnreachableTripServiceAlsoOpensIt() {
        server.stop(0);
        client.assign(UUID.randomUUID(), UUID.randomUUID());
        client.assign(UUID.randomUUID(), UUID.randomUUID());
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }
}
