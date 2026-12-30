package com.ridedispatch.payment.adapter.out.psp;

import com.ridedispatch.payment.application.PspClient;
import com.ridedispatch.payment.domain.PspResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The provider over HTTP. Classification is the point of this class:
 * <ul>
 *   <li><b>NotExecuted</b> — 503 (the provider's contract: not processed), connection refused, or a connect timeout:
 *       the request never reached it;</li>
 *   <li><b>Unknown</b> — a timeout after the request was sent, any other 5xx, a broken response: it may have acted;</li>
 *   <li>business answers — 402 decline, 4xx rejections — are definitive.</li>
 * </ul>
 */
public class HttpPspClient implements PspClient {

    private final URI base;
    private final String bearer;
    private final Duration timeout;
    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();
    private final MeterRegistry meters;

    public HttpPspClient(URI base, String apiKey, Duration connectTimeout, Duration timeout, MeterRegistry meters,
            io.micrometer.observation.ObservationRegistry observations) {
        this.base = base;
        this.bearer = "Bearer " + apiKey;
        this.timeout = timeout;
        HttpClient client = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        this.http = io.micrometer.java11.instrument.binder.jdk.MicrometerHttpClient.instrumentationBuilder(client, meters)
                .observationRegistry(observations).build();
        this.meters = meters;
    }

    @Override
    public PspResponse authorize(String key, UUID customer, UUID reference, BigDecimal amount, Currency currency) {
        return send("authorize", post("/v1/authorizations", key, Map.of("customer", customer.toString(),
                "reference", reference.toString(), "amount", amount.toPlainString(), "currency", currency.getCurrencyCode())));
    }

    @Override
    public PspResponse capture(String key, String authorizationId, BigDecimal amount) {
        return send("capture", post("/v1/authorizations/" + authorizationId + "/capture", key, Map.of("amount", amount.toPlainString())));
    }

    @Override
    public PspResponse voidAuthorization(String key, String authorizationId) {
        return send("void", post("/v1/authorizations/" + authorizationId + "/void", key, Map.of()));
    }

    @Override
    public PspResponse lookup(String key) {
        HttpRequest request = request("/v1/operations/" + URLEncoder.encode(key, StandardCharsets.UTF_8)).GET().build();
        Timer.Sample sample = Timer.start(meters);
        String outcome = "unknown";
        try {
            HttpResponse<String> r = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 404) {
                outcome = "never_seen";
                return new PspResponse.NeverSeen();
            }
            if (r.statusCode() != 200) {
                return new PspResponse.Unknown("lookup HTTP " + r.statusCode());
            }
            JsonNode stored = json.readTree(r.body());
            PspResponse result = classify(stored.path("httpStatus").asInt(), stored.path("body"));
            outcome = "found";
            // A stored 503 cannot exist (not-executed requests are not remembered); treat anything odd as unknown.
            return result instanceof PspResponse.NotExecuted ? new PspResponse.Unknown("stored transient outcome") : result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new PspResponse.Unknown("interrupted");
        } catch (IOException | RuntimeException e) {
            return new PspResponse.Unknown("lookup failed: " + e);   // a failed lookup proves nothing
        } finally {
            sample.stop(callTimer("lookup", outcome));
        }
    }

    private HttpRequest post(String path, String key, Map<String, String> body) {
        return request(path).header("Idempotency-Key", key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(base.resolve(path)).timeout(timeout).header("Authorization", bearer);
    }

    private PspResponse send(String operation, HttpRequest request) {
        Timer.Sample sample = Timer.start(meters);
        PspResponse result;
        try {
            HttpResponse<String> r = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body;
            try {
                body = json.readTree(r.body());
            } catch (RuntimeException e) {
                body = json.createObjectNode();
            }
            result = classify(r.statusCode(), body);
        } catch (HttpConnectTimeoutException | ConnectException e) {
            result = new PspResponse.NotExecuted("not connected: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result = new PspResponse.Unknown("interrupted");
        } catch (IOException e) {   // incl. HttpTimeoutException after sending: it may have happened
            result = new PspResponse.Unknown(e.getClass().getSimpleName());
        }
        sample.stop(callTimer(operation, result.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT)));
        return result;
    }

    /** With histogram buckets, so provider latency percentiles can be graphed and alerted on. */
    private Timer callTimer(String operation, String outcome) {
        return Timer.builder("payment.psp.calls").tag("operation", operation).tag("outcome", outcome)
                .publishPercentileHistogram().description("Calls to the payment provider").register(meters);
    }

    /** Maps a provider HTTP answer (live or stored) to the state machine's vocabulary. */
    static PspResponse classify(int status, JsonNode body) {
        if (status == 200 || status == 201) {
            String authorizationId = body.path("authorizationId").asString(null);
            String amount = body.path("amount").asString(null);
            return new PspResponse.Succeeded(authorizationId, amount == null ? null : new BigDecimal(amount));
        }
        if (status == 402) {
            return new PspResponse.Declined(body.path("code").asString("declined"));
        }
        if (status == 503) {
            return new PspResponse.NotExecuted("503");
        }
        if (status >= 500) {
            return new PspResponse.Unknown("HTTP " + status);
        }
        if (status == 401 || status == 429) {
            // Misconfiguration or throttling: the provider did not act; retrying with backoff is right.
            return new PspResponse.NotExecuted("HTTP " + status);
        }
        return new PspResponse.Rejected(body.path("error").asString("HTTP " + status));
    }
}
