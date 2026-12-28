package com.ridedispatch.dispatch.adapter.out.http;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Obtains and caches dispatch-service's own access token (OAuth2 client credentials against user-service), refreshing
 * a minute before expiry. Thread-safe.
 */
public class ServiceTokenProvider {

    private static final Duration REFRESH_MARGIN = Duration.ofSeconds(60);

    private final HttpClient http;
    private final URI tokenEndpoint;
    private final String basicAuth;
    private final JsonMapper json;
    private final Clock clock;
    private @Nullable String token;
    private Instant refreshAt = Instant.EPOCH;

    public ServiceTokenProvider(HttpClient http, URI tokenEndpoint, String clientId, String clientSecret, JsonMapper json, Clock clock) {
        this.http = http;
        this.tokenEndpoint = tokenEndpoint;
        String pair = URLEncoder.encode(clientId, StandardCharsets.UTF_8) + ":" + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8);
        this.basicAuth = "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
        this.json = json;
        this.clock = clock;
    }

    public synchronized String token() {
        if (token == null || !clock.instant().isBefore(refreshAt)) {
            fetch();
        }
        return token;
    }

    /** Forces a new token on the next call (e.g. after a 401: keys rotated or token revoked). */
    public synchronized void invalidate() {
        token = null;
    }

    private void fetch() {
        HttpRequest request = HttpRequest.newBuilder(tokenEndpoint)
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", basicAuth)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("token endpoint returned " + response.statusCode());
            }
            JsonNode body = json.readTree(response.body());
            token = body.path("access_token").asString();
            refreshAt = clock.instant().plusSeconds(body.path("expires_in").asLong()).minus(REFRESH_MARGIN);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("token endpoint unreachable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted fetching service token", e);
        }
    }
}
