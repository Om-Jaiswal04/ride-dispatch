package com.ridedispatch.mockpsp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The provider's HTTP API (all JSON; {@code Authorization: Bearer <api key>} required on {@code /v1/**}):
 *
 * <pre>
 *   POST /v1/authorizations                 Idempotency-Key  {customer, reference, amount, currency}
 *        → 201 AUTHORIZED {authorizationId} | 402 DECLINED {code}
 *   POST /v1/authorizations/{id}/capture    Idempotency-Key  {amount} → 200 CAPTURED | 409 | 422
 *   POST /v1/authorizations/{id}/void       Idempotency-Key            → 200 VOIDED | 409
 *   GET  /v1/operations/{idempotencyKey}    → 200 {operation, httpStatus, body} | 404 (never executed)
 *   PUT  /admin/faults  {latencyMs, errorRate, timeoutAfterSuccessRate, declineRate, hangMs}
 *   POST /admin/script  {"outcomes": ["TIMEOUT_AFTER_SUCCESS", "ERROR_BEFORE", ...]}
 *   GET  /admin/ledger  → every authorization with status, captured amount and capture executions
 *   POST /admin/reset
 * </pre>
 *
 * 503 means "not processed, retry"; a timeout means "unknown — look the key up before retrying".
 */
public final class PspHttpServer implements AutoCloseable {

    private static final Pattern CAPTURE = Pattern.compile("^/v1/authorizations/([A-Za-z0-9_]+)/capture$");
    private static final Pattern VOID = Pattern.compile("^/v1/authorizations/([A-Za-z0-9_]+)/void$");
    private static final Pattern OPERATION = Pattern.compile("^/v1/operations/([^/]{1,255})$");
    private static final int MAX_BODY = 16 * 1024;

    private final PspLedger ledger;
    private final byte[] apiKey;
    private final HttpServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final JsonMapper json = JsonMapper.builder().build();

    public PspHttpServer(PspLedger ledger, String apiKey, String host, int port) throws IOException {
        this.ledger = ledger;
        this.apiKey = ("Bearer " + apiKey).getBytes(StandardCharsets.UTF_8);
        this.server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    public PspHttpServer start() {
        server.start();
        return this;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String baseUrl() {
        return "http://" + server.getAddress().getHostString() + ":" + port();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/admin/")) {
                admin(exchange, method, path);
                return;
            }
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !MessageDigest.isEqual(apiKey, auth.getBytes(StandardCharsets.UTF_8))) {
                send(exchange, new PspLedger.Result(401, Map.of("error", "invalid_api_key"), 0, false));
                return;
            }
            sleep(ledger.faults().latencyMs());
            String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            Matcher m;
            PspLedger.Result result;
            if (method.equals("POST") && path.equals("/v1/authorizations")) {
                JsonNode body = body(exchange);
                result = ledger.authorize(key, body.path("customer").asString(""), body.path("reference").asString(""),
                        decimal(body.path("amount")), body.path("currency").asString(""));
            } else if (method.equals("POST") && (m = CAPTURE.matcher(path)).matches()) {
                result = ledger.capture(key, m.group(1), decimal(body(exchange).path("amount")));
            } else if (method.equals("POST") && (m = VOID.matcher(path)).matches()) {
                result = ledger.voidAuthorization(key, m.group(1));
            } else if (method.equals("GET") && (m = OPERATION.matcher(path)).matches()) {
                result = ledger.lookup(m.group(1)).map(view -> new PspLedger.Result(200, view, 0, false))
                        .orElse(new PspLedger.Result(404, Map.of("error", "unknown_operation"), 0, false));
            } else {
                result = new PspLedger.Result(404, Map.of("error", "not_found"), 0, false);
            }
            sleep(result.delayMs());   // timeout-after-success: the work is done, the answer is late
            send(exchange, result);
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException e) {
            send(exchange, new PspLedger.Result(400, Map.of("error", "invalid_request"), 0, false));
        } finally {
            exchange.close();
        }
    }

    private void admin(HttpExchange exchange, String method, String path) throws IOException {
        switch (method + " " + path) {
            case "PUT /admin/faults" -> {
                JsonNode f = body(exchange);
                ledger.setFaults(new Faults(f.path("latencyMs").asLong(0), f.path("errorRate").asDouble(0),
                        f.path("timeoutAfterSuccessRate").asDouble(0), f.path("declineRate").asDouble(0), f.path("hangMs").asLong(10_000)));
                send(exchange, new PspLedger.Result(200, Map.of("faults", ledger.faults().toString()), 0, false));
            }
            case "POST /admin/script" -> {
                List<PspLedger.Scripted> outcomes = new ArrayList<>();
                body(exchange).path("outcomes").forEach(o -> outcomes.add(PspLedger.Scripted.valueOf(o.asString())));
                ledger.script(outcomes);
                send(exchange, new PspLedger.Result(200, Map.of("scripted", outcomes.size()), 0, false));
            }
            case "GET /admin/ledger" -> {
                List<Map<String, Object>> auths = new ArrayList<>();
                for (PspLedger.Authorization a : ledger.authorizations()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", a.id());
                    row.put("customer", a.customer());
                    row.put("reference", a.reference());
                    row.put("amount", a.amount().toPlainString());
                    row.put("currency", a.currency());
                    row.put("status", a.status().name());
                    row.put("captured", a.captured().toPlainString());
                    row.put("captureExecutions", a.captureExecutions());
                    auths.add(row);
                }
                send(exchange, new PspLedger.Result(200, Map.of("authorizations", auths, "declined", ledger.declinedCount()), 0, false));
            }
            case "POST /admin/reset" -> {
                ledger.reset(42);
                send(exchange, new PspLedger.Result(200, Map.of("reset", true), 0, false));
            }
            default -> send(exchange, new PspLedger.Result(404, Map.of("error", "not_found"), 0, false));
        }
    }

    private JsonNode body(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) {
                throw new IllegalArgumentException("body too large");
            }
            JsonNode node = json.readTree(bytes);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("expected a JSON object");
            }
            return node;
        }
    }

    private static BigDecimal decimal(JsonNode node) {
        if (!node.isString() && !node.isNumber()) {
            throw new IllegalArgumentException("amount required");
        }
        return new BigDecimal(node.asString());
    }

    private void send(HttpExchange exchange, PspLedger.Result result) throws IOException {
        byte[] bytes = json.writeValueAsBytes(result.body());
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(result.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (IOException clientGone) {
            // The caller timed out and closed the connection; the outcome is stored either way.
        }
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
