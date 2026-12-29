package com.ridedispatch.mockpsp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PspHttpServerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private final PspLedger ledger = new PspLedger(7);
    private PspHttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = new PspHttpServer(ledger, "sk_test", "127.0.0.1", 0).start();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> call(String method, String path, String key, String body, Duration timeout) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(server.baseUrl() + path)).timeout(timeout)
                .header("Authorization", "Bearer sk_test").header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> call(String method, String path, String key, String body) throws Exception {
        return call(method, path, key, body, Duration.ofSeconds(5));
    }

    private static JsonNode json(HttpResponse<String> r) {
        return JSON.readTree(r.body());
    }

    @Test
    void authorizeCaptureAndLookUpOverHttp() throws Exception {
        HttpResponse<String> auth = call("POST", "/v1/authorizations", "t1:AUTHORIZE",
                "{\"customer\":\"r1\",\"reference\":\"t1\",\"amount\":\"180.00\",\"currency\":\"INR\"}");
        assertThat(auth.statusCode()).isEqualTo(201);
        String id = json(auth).path("authorizationId").asString();

        HttpResponse<String> capture = call("POST", "/v1/authorizations/" + id + "/capture", "t1:CAPTURE", "{\"amount\":\"150.00\"}");
        assertThat(capture.statusCode()).isEqualTo(200);
        assertThat(json(capture).path("status").asString()).isEqualTo("CAPTURED");

        HttpResponse<String> lookup = call("GET", "/v1/operations/t1:CAPTURE", null, null);
        assertThat(json(lookup).path("httpStatus").asInt()).isEqualTo(200);
        assertThat(json(lookup).path("body").path("status").asString()).isEqualTo("CAPTURED");
        assertThat(call("GET", "/v1/operations/never-sent", null, null).statusCode()).isEqualTo(404);
    }

    @Test
    void aSuccessWhoseAnswerNeverArrivesCanBeResolvedByKey() throws Exception {
        ledger.setFaults(new Faults(0, 0, 0, 0, 3_000));
        ledger.script(List.of(PspLedger.Scripted.TIMEOUT_AFTER_SUCCESS));
        assertThatThrownBy(() -> call("POST", "/v1/authorizations", "t2:AUTHORIZE",
                "{\"customer\":\"r\",\"reference\":\"t2\",\"amount\":\"10\",\"currency\":\"INR\"}", Duration.ofMillis(500)))
                .isInstanceOf(HttpTimeoutException.class);
        HttpResponse<String> lookup = call("GET", "/v1/operations/t2:AUTHORIZE", null, null);
        assertThat(lookup.statusCode()).isEqualTo(200);
        assertThat(json(lookup).path("body").path("status").asString()).isEqualTo("AUTHORIZED");
        assertThat(ledger.authorizations()).hasSize(1);
    }

    @Test
    void requestsNeedTheApiKeyAndWellFormedInput() throws Exception {
        HttpResponse<String> noKey = http.send(HttpRequest.newBuilder(URI.create(server.baseUrl() + "/v1/operations/x")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(noKey.statusCode()).isEqualTo(401);
        assertThat(call("POST", "/v1/authorizations", "k", "not json").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/v1/authorizations", null,
                "{\"customer\":\"r\",\"reference\":\"t\",\"amount\":\"10\",\"currency\":\"INR\"}").statusCode())
                .as("idempotency key required").isEqualTo(400);
        assertThat(call("POST", "/v1/authorizations/nope/capture", "k2", "{\"amount\":\"1\"}").statusCode()).isEqualTo(404);
    }

    @Test
    void adminEndpointsConfigureFaultsAndExposeTheLedger() throws Exception {
        assertThat(call("PUT", "/admin/faults", null, "{\"errorRate\":1.0}").statusCode()).isEqualTo(200);
        assertThat(call("POST", "/v1/authorizations", "k", "{\"customer\":\"r\",\"reference\":\"t\",\"amount\":\"10\",\"currency\":\"INR\"}")
                .statusCode()).isEqualTo(503);
        call("PUT", "/admin/faults", null, "{}");
        call("POST", "/admin/script", null, "{\"outcomes\":[\"DECLINE\"]}");
        assertThat(call("POST", "/v1/authorizations", "k", "{\"customer\":\"r\",\"reference\":\"t\",\"amount\":\"10\",\"currency\":\"INR\"}")
                .statusCode()).isEqualTo(402);
        JsonNode view = json(call("GET", "/admin/ledger", null, null));
        assertThat(view.path("declined").asInt()).isEqualTo(1);
        call("POST", "/admin/reset", null, null);
        assertThat(json(call("GET", "/admin/ledger", null, null)).path("declined").asInt()).isZero();
    }
}
