package com.ridedispatch.common.test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Minimal JSON-over-HTTP client for black-box tests against a service started on a random port: real sockets, real
 * serialization, real filters — nothing mocked between the test and the server.
 */
public final class HttpTestClient {

    /** A response with its body parsed as JSON (a null node when the body is empty or not JSON). */
    public record Response(int status, HttpResponse<String> raw, JsonNode body) {

        public String text(String field) {
            return body.path(field).asString();
        }

        public @Nullable String header(String name) {
            return raw.headers().firstValue(name).orElse(null);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final String baseUrl;

    public HttpTestClient(int port) {
        this.baseUrl = "http://localhost:" + port;
    }

    public String url(String path) {
        return baseUrl + path;
    }

    public Response get(String path, @Nullable String bearerToken) {
        return send(HttpRequest.newBuilder(URI.create(url(path))).GET(), bearerToken, Map.of());
    }

    public Response post(String path, @Nullable Object body, @Nullable String bearerToken) {
        return post(path, body, bearerToken, Map.of());
    }

    public Response post(String path, @Nullable Object body, @Nullable String bearerToken, Map<String, String> headers) {
        return withBody("POST", path, body, bearerToken, headers);
    }

    /** {@code application/x-www-form-urlencoded} POST (e.g. OAuth2 token requests). */
    public Response postForm(String path, Map<String, String> form, Map<String, String> headers) {
        String body = form.entrySet().stream()
                .map(e -> java.net.URLEncoder.encode(e.getKey(), java.nio.charset.StandardCharsets.UTF_8) + "="
                        + java.net.URLEncoder.encode(e.getValue(), java.nio.charset.StandardCharsets.UTF_8))
                .collect(java.util.stream.Collectors.joining("&"));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url(path)))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        return send(request, null, headers);
    }

    public Response put(String path, @Nullable Object body, @Nullable String bearerToken) {
        return withBody("PUT", path, body, bearerToken, Map.of());
    }

    private Response withBody(String method, String path, @Nullable Object body, @Nullable String bearerToken,
            Map<String, String> headers) {
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : JSON.writeValueAsString(body));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url(path))).method(method, publisher);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return send(request, bearerToken, headers);
    }

    private Response send(HttpRequest.Builder request, @Nullable String bearerToken, Map<String, String> headers) {
        if (bearerToken != null) {
            request.header("Authorization", "Bearer " + bearerToken);
        }
        headers.forEach(request::header);
        try {
            HttpResponse<String> raw = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(raw.statusCode(), raw, parse(raw));
        } catch (IOException e) {
            throw new IllegalStateException("HTTP call failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static JsonNode parse(HttpResponse<String> raw) {
        String contentType = raw.headers().firstValue("Content-Type").orElse("");
        if (raw.body().isBlank() || !contentType.contains("json")) {
            return JSON.nullNode();
        }
        return JSON.readTree(raw.body());
    }

    /** Runs {@code task} on {@code threads} threads released at the same instant; returns results in task order. */
    public static <T> List<T> runConcurrently(int threads, IntFunction<T> task) throws InterruptedException, ExecutionException {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int n = i;
                Callable<T> call = () -> {
                    start.await();
                    return task.apply(n);
                };
                futures.add(pool.submit(call));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
