package com.ridedispatch.dispatch.adapter.out.http;

import com.ridedispatch.dispatch.application.TripCommands;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * trip-service's internal command API. Bounded retries (3 attempts, short backoff) on connection errors and 5xx — the
 * commands are idempotent, so retrying is safe. 409 is a definitive "no" and never retried. Exhausted retries yield
 * {@link TripCommands.Result#UNAVAILABLE}: the outcome is unknown and the caller must not assume either way.
 *
 * <p>A circuit breaker guards every attempt: when trip-service keeps failing (5xx, I/O errors, timeouts), calls stop
 * for a while and return UNAVAILABLE at once — dispatch retries the confirmation later anyway — instead of piling up
 * retries against a struggling service. Business answers (2xx / 4xx) count as successes.
 */
public class TripServiceClient implements TripCommands {

    private static final Logger log = LoggerFactory.getLogger(TripServiceClient.class);
    private static final int ATTEMPTS = 3;

    private final HttpClient http;
    private final URI baseUrl;
    private final ServiceTokenProvider tokens;
    private final JsonMapper json;
    private final Duration timeout;
    private final CircuitBreaker breaker;

    /** Thrown into the breaker's statistics for a 5xx answer (never escapes this class). */
    private static final class ServerError extends RuntimeException {
        ServerError(int status) {
            super("HTTP " + status, null, false, false);
        }
    }

    public TripServiceClient(HttpClient http, URI baseUrl, ServiceTokenProvider tokens, JsonMapper json, Duration timeout,
            CircuitBreaker breaker) {
        this.http = http;
        this.baseUrl = baseUrl;
        this.tokens = tokens;
        this.json = json;
        this.timeout = timeout;
        this.breaker = breaker;
    }

    /**
     * Opens after half of the last 20 calls failed (at least 10 calls) or 80% were slower than 2 s; tries again with 3
     * calls after 10 s.
     */
    public static CircuitBreakerConfig defaultBreakerConfig() {
        return CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(20)
                .minimumNumberOfCalls(10)
                .failureRateThreshold(50)
                .slowCallDurationThreshold(Duration.ofSeconds(2))
                .slowCallRateThreshold(80)
                .waitDurationInOpenState(Duration.ofSeconds(10))
                .permittedNumberOfCallsInHalfOpenState(3)
                .build();
    }

    public CircuitBreaker.State breakerState() {
        return breaker.getState();
    }

    @Override
    public Result assign(UUID tripId, UUID driverId) {
        return post("/internal/v1/trips/" + tripId + "/assignment", "{\"driverId\":\"" + driverId + "\"}");
    }

    @Override
    public Result noDriverFound(UUID tripId) {
        return post("/internal/v1/trips/" + tripId + "/no-driver-found", null);
    }

    private Result post(String path, @Nullable String body) {
        boolean refreshedToken = false;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            if (!breaker.tryAcquirePermission()) {
                return Result.UNAVAILABLE;   // open: trip-service is failing; do not add load (the caller retries later)
            }
            long started = System.nanoTime();
            try {
                HttpRequest.Builder request = HttpRequest.newBuilder(baseUrl.resolve(path))
                        .timeout(timeout)
                        .header("Authorization", "Bearer " + tokens.token());
                if (body != null) {
                    request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
                } else {
                    request.POST(HttpRequest.BodyPublishers.noBody());
                }
                HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                long elapsed = System.nanoTime() - started;
                if (status >= 500) {
                    breaker.onError(elapsed, TimeUnit.NANOSECONDS, new ServerError(status));
                } else {
                    breaker.onSuccess(elapsed, TimeUnit.NANOSECONDS);
                }
                if (status == 200) {
                    return Result.OK;
                }
                if (status == 409) {
                    return "DRIVER_BUSY".equals(code(response.body())) ? Result.DRIVER_BUSY : Result.REJECTED;
                }
                if (status == 404) {
                    return Result.REJECTED;
                }
                if (status == 401 && !refreshedToken) {
                    tokens.invalidate();
                    refreshedToken = true;
                    attempt--;   // a token refresh does not count as an attempt
                    continue;
                }
                log.warn("trip-service {} returned {} (attempt {}/{})", path, status, attempt, ATTEMPTS);
            } catch (java.io.IOException | IllegalStateException e) {
                breaker.onError(System.nanoTime() - started, TimeUnit.NANOSECONDS, e);
                log.warn("trip-service {} failed (attempt {}/{}): {}", path, attempt, ATTEMPTS, e.toString());
            } catch (InterruptedException e) {
                breaker.releasePermission();
                Thread.currentThread().interrupt();
                return Result.UNAVAILABLE;
            }
            sleep(100L * (1L << attempt));
        }
        return Result.UNAVAILABLE;
    }

    private @Nullable String code(String body) {
        try {
            return json.readTree(body).path("code").asString(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
