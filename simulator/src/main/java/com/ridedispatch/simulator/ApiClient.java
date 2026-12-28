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
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The public REST API, through the API gateway. */
final class ApiClient {

    record Tokens(String accessToken, String refreshToken, Instant accessExpiresAt) {
    }

    /** The parts of a ride the simulator uses. {@code startCode} is only ever present for the rider. */
    record Ride(String status, GeoPoint pickup, GeoPoint dropoff, @Nullable String startCode) {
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
        return login(account.email(), password);
    }

    void ensureRiderAccount(RiderAccount account, String password) {
        HttpResponse<String> r = send("POST", "/api/v1/auth/signup", null, Map.of(
                "role", "RIDER", "name", "Sim Rider " + account.index(), "email", account.email(),
                "phone", account.phone(), "password", password));
        if (r.statusCode() != 201 && r.statusCode() != 409) {
            throw new ApiException("signup", r.statusCode(), r.body());
        }
    }

    Tokens login(String email, String password) {
        return tokens("login", send("POST", "/api/v1/auth/login", null, Map.of("email", email, "password", password)));
    }

    /** @return HTTP status: 200 assigned, 202 confirming, 409 too late, ... */
    int acceptOffer(Tokens tokens, String offerId) {
        return send("POST", "/api/v1/offers/" + offerId + "/accept", tokens.accessToken(), null).statusCode();
    }

    int declineOffer(Tokens tokens, String offerId) {
        return send("POST", "/api/v1/offers/" + offerId + "/decline", tokens.accessToken(), null).statusCode();
    }

    /** A priced ride: the signed token to request it with, and the surge it was priced at. */
    record PricedQuote(String token, double surgeMultiplier) {
    }

    PricedQuote quote(Tokens tokens, GeoPoint pickup, GeoPoint dropoff, String vehicleType) {
        HttpResponse<String> r = send("POST", "/api/v1/quotes", tokens.accessToken(), Map.of(
                "pickup", Map.of("lat", pickup.lat(), "lng", pickup.lng()),
                "dropoff", Map.of("lat", dropoff.lat(), "lng", dropoff.lng()),
                "vehicleType", vehicleType));
        if (r.statusCode() != 200) {
            throw new ApiException("quote", r.statusCode(), r.body());
        }
        JsonNode body = json.readTree(r.body());
        return new PricedQuote(body.path("quote").asString(), body.path("surgeMultiplier").asDouble());
    }

    /** @return the ride id */
    String requestRide(Tokens tokens, String idempotencyKey, String quote) {
        HttpRequest.Builder request = HttpRequest.newBuilder(gateway.resolve("/api/v1/rides"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + tokens.accessToken())
                .header("Idempotency-Key", idempotencyKey)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("quote", quote))));
        HttpResponse<String> r = execute(request, "request ride");
        if (r.statusCode() != 202) {
            throw new ApiException("request ride", r.statusCode(), r.body());
        }
        return json.readTree(r.body()).path("id").asString();
    }

    /** @return the ride, or {@code null} if it is not (or not yet) visible to the caller (404) */
    @Nullable Ride ride(Tokens tokens, String rideId) {
        HttpResponse<String> r = send("GET", "/api/v1/rides/" + rideId, tokens.accessToken(), null);
        if (r.statusCode() == 404) {
            return null;
        }
        if (r.statusCode() != 200) {
            throw new ApiException("get ride", r.statusCode(), r.body());
        }
        JsonNode body = json.readTree(r.body());
        String code = body.path("startCode").asString("");
        return new Ride(body.path("status").asString(), point(body.path("pickup")), point(body.path("dropoff")),
                code.isEmpty() ? null : code);
    }

    /** @return HTTP status: 200 cancelled, 409 already ended */
    int cancelRide(Tokens tokens, String rideId, String reason) {
        return transientChecked("cancel ride",
                send("POST", "/api/v1/rides/" + rideId + "/cancel", tokens.accessToken(), Map.of("reason", reason)));
    }

    /** @return HTTP status: 200 arrived, 409 the ride is no longer waiting for this driver */
    int markArrived(Tokens tokens, String rideId) {
        return transientChecked("arrived", send("POST", "/api/v1/rides/" + rideId + "/arrived", tokens.accessToken(), null));
    }

    /** @return HTTP status: 200 started, 422 wrong code, 409 locked or no longer startable */
    int startRide(Tokens tokens, String rideId, String code) {
        return transientChecked("start", send("POST", "/api/v1/rides/" + rideId + "/start", tokens.accessToken(), Map.of("code", code)));
    }

    /** @return HTTP status: 200 completed, 409 not in progress */
    int completeRide(Tokens tokens, String rideId, GeoPoint end) {
        return transientChecked("complete", send("POST", "/api/v1/rides/" + rideId + "/complete", tokens.accessToken(),
                Map.of("end", Map.of("lat", end.lat(), "lng", end.lng()))));
    }

    /** Transient statuses become exceptions (so {@link Retry} retries them); every other status is returned. */
    private static int transientChecked(String operation, HttpResponse<String> r) {
        if (Retry.isTransient(r.statusCode())) {
            throw new ApiException(operation, r.statusCode(), r.body());
        }
        return r.statusCode();
    }

    private static GeoPoint point(JsonNode node) {
        return GeoPoint.of(node.path("lat").asDouble(), node.path("lng").asDouble());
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
        HttpRequest.Builder request = HttpRequest.newBuilder(gateway.resolve(path)).timeout(Duration.ofSeconds(30));
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return execute(request, method + " " + path);
    }

    private HttpResponse<String> execute(HttpRequest.Builder request, String operation) {
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ApiException(operation, -1, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(operation, -1, "interrupted");
        }
    }
}
