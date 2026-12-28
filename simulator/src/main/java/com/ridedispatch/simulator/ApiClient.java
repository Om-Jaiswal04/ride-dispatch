package com.ridedispatch.simulator;

import com.ridedispatch.common.domain.GeoPoint;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The public REST API, through the API gateway. */
final class ApiClient {

    record Tokens(String accessToken, String refreshToken, Instant accessExpiresAt) {
    }

    static final class ApiException extends RuntimeException {
        final int status;

        ApiException(String operation, int status, String body) {
            super(operation + " failed: HTTP " + status + " " + body);
            this.status = status;
        }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final URI gateway;

    ApiClient(URI gateway) {
        this.gateway = gateway;
    }

    /** Creates the account; an existing account (409) is fine — the simulator reuses accounts across runs. */
    void ensureDriverAccount(DriverAccount account, String password) {
        HttpResponse<String> r = send("POST", "/api/v1/auth/signup", null, Map.of(
                "role", "DRIVER", "name", "Sim Driver " + account.index(), "email", account.email(),
                "phone", account.phone(), "password", password,
                "vehicle", Map.of("type", account.vehicleType(), "plate", account.plate())));
        if (r.statusCode() != 201 && r.statusCode() != 409) {
            throw new ApiException("signup", r.statusCode(), r.body());
        }
    }

    Tokens login(DriverAccount account, String password) {
        return tokens("login", send("POST", "/api/v1/auth/login", null, Map.of("email", account.email(), "password", password)));
    }

    Tokens refresh(Tokens tokens) {
        return tokens("refresh", send("POST", "/api/v1/auth/refresh", null, Map.of("refreshToken", tokens.refreshToken())));
    }

    void goOnline(Tokens tokens, GeoPoint at) {
        HttpResponse<String> r = send("PUT", "/api/v1/drivers/me/availability", tokens.accessToken(),
                Map.of("status", "AVAILABLE", "location", Map.of("lat", at.lat(), "lng", at.lng())));
        if (r.statusCode() != 200) {
            throw new ApiException("go online", r.statusCode(), r.body());
        }
    }

    void goOffline(Tokens tokens) {
        HttpResponse<String> r = send("PUT", "/api/v1/drivers/me/availability", tokens.accessToken(), Map.of("status", "OFFLINE"));
        if (r.statusCode() != 200) {
            throw new ApiException("go offline", r.statusCode(), r.body());
        }
    }

    private Tokens tokens(String operation, HttpResponse<String> r) {
        if (r.statusCode() != 200) {
            throw new ApiException(operation, r.statusCode(), r.body());
        }
        JsonNode body = json.readTree(r.body());
        return new Tokens(body.path("access_token").asString(), body.path("refresh_token").asString(),
                Instant.now().plusSeconds(body.path("expires_in").asLong()));
    }

    private HttpResponse<String> send(String method, String path, String bearer, Object body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(gateway.resolve(path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ApiException(method + " " + path, -1, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(method + " " + path, -1, "interrupted");
        }
    }
}
