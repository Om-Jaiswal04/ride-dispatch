package com.ridedispatch.dispatch.adapter.out.http;

import com.ridedispatch.dispatch.application.TripCommands;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * trip-service's internal command API. Bounded retries (3 attempts, short backoff) on connection errors and 5xx — the
 * commands are idempotent, so retrying is safe. 409 is a definitive "no" and never retried. Exhausted retries yield
 * {@link TripCommands.Result#UNAVAILABLE}: the outcome is unknown and the caller must not assume either way.
 */
public class TripServiceClient implements TripCommands {

    private static final Logger log = LoggerFactory.getLogger(TripServiceClient.class);
    private static final int ATTEMPTS = 3;

    private final HttpClient http;
    private final URI baseUrl;
    private final ServiceTokenProvider tokens;
    private final JsonMapper json;
    private final Duration timeout;

    public TripServiceClient(HttpClient http, URI baseUrl, ServiceTokenProvider tokens, JsonMapper json, Duration timeout) {
        this.http = http;
        this.baseUrl = baseUrl;
        this.tokens = tokens;
        this.json = json;
        this.timeout = timeout;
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
                log.warn("trip-service {} failed (attempt {}/{}): {}", path, attempt, ATTEMPTS, e.toString());
            } catch (InterruptedException e) {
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
