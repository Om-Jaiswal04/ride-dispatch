package com.ridedispatch.common.web.shedding;

import com.ridedispatch.common.web.error.CommonErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Bounds in-flight requests per instance and rejects the excess immediately with {@code 503 Service Unavailable}
 * and {@code Retry-After}.
 *
 * <p>Why: with virtual threads there is no thread pool to act as an implicit bulkhead — every accepted request gets a
 * thread, and its stack and buffers live on the heap. A burst of thousands of concurrent requests (reconnect storm
 * after an outage, all drivers going online at shift start) therefore turns into an OutOfMemoryError instead of
 * queueing. Rejecting fast is cheaper than queueing: a shed request costs microseconds and no memory, and well-behaved
 * clients retry with backoff. Runs before authentication, so shed requests do no JWT work either.
 */
public class LoadSheddingFilter extends OncePerRequestFilter {

    private static final byte[] BODY = ("{\"type\":\"about:blank\",\"title\":\"Service Unavailable\",\"status\":503,"
            + "\"detail\":\"The service is at capacity. Retry shortly.\",\"code\":\"" + CommonErrorCode.SERVICE_UNAVAILABLE.code() + "\"}")
            .getBytes(StandardCharsets.UTF_8);

    private final LoadSheddingProperties properties;
    private final Semaphore permits;
    private final Counter shed;

    public LoadSheddingFilter(LoadSheddingProperties properties, MeterRegistry meters) {
        this.properties = properties;
        this.permits = new Semaphore(properties.maxConcurrentRequests());
        this.shed = Counter.builder("rd.http.requests.shed")
                .description("Requests rejected with 503 because the instance was at its concurrency limit").register(meters);
        Gauge.builder("rd.http.requests.inflight", permits, p -> properties.maxConcurrentRequests() - p.availablePermits())
                .description("Requests currently being processed (load-shedding view)").register(meters);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return properties.exemptPathPrefixes().stream().anyMatch(path::startsWith);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!permits.tryAcquire()) {
            shed.increment();
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setHeader(HttpHeaders.RETRY_AFTER, Integer.toString(properties.retryAfterSeconds()));
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getOutputStream().write(BODY);
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            permits.release();
        }
    }
}
