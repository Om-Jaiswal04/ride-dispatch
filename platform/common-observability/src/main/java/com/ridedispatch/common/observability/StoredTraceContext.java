package com.ridedispatch.common.observability;

import io.micrometer.tracing.Link;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Carries a trace across work that is persisted and resumed later on another thread or instance — an outbox row
 * published by the relay, a dispatch session stepped by a poller. {@link #capture()} renders the current span as a
 * W3C {@code traceparent}; {@link #continueAs} runs work in a child span of a stored one; {@link #linkedTo} starts a new
 * trace linked to a stored one (a different user's request about the same ride).
 *
 * <p>Without tracing (no tracer in the context) every method degrades to plain execution.
 */
public final class StoredTraceContext {

    private static final String TRACEPARENT = "traceparent";
    private static final StoredTraceContext NOOP = new StoredTraceContext(null, null);

    private final @Nullable Tracer tracer;
    private final @Nullable Propagator propagator;

    public StoredTraceContext(@Nullable Tracer tracer, @Nullable Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public static StoredTraceContext noop() {
        return NOOP;
    }

    /** The current span as a W3C traceparent, or null when there is none. */
    public @Nullable String capture() {
        if (tracer == null || propagator == null) {
            return null;
        }
        TraceContext context = tracer.currentTraceContext().context();
        if (context == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(context, carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    /** Runs {@code work} in a span named {@code name}, a child of {@code traceparent} (a new trace if it is null). */
    @SuppressWarnings("try")   // the scope is the point: it makes the span current for the work
    public <T> T continueAs(@Nullable String traceparent, String name, Supplier<T> work) {
        if (tracer == null || propagator == null) {
            return work.get();
        }
        Span.Builder builder = traceparent == null ? tracer.spanBuilder() : propagator.extract(Map.of(TRACEPARENT, traceparent), Map::get);
        Span span = builder.name(name).start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            return work.get();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    /** {@code 00-<32 hex trace id>-<16 hex span id>-<2 hex flags>}; anything else is ignored. */
    private @Nullable TraceContext parse(@Nullable String traceparent) {
        if (tracer == null || traceparent == null || !traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")) {
            return null;
        }
        String[] parts = traceparent.split("-");
        boolean sampled = (Integer.parseInt(parts[3], 16) & 0x01) == 1;
        return tracer.traceContextBuilder().traceId(parts[1]).spanId(parts[2]).sampled(sampled).build();
    }

    /** Runs {@code work} in a new span of the current trace, linked to the stored one (if any). */
    @SuppressWarnings("try")
    public <T> T linkedTo(@Nullable String traceparent, String name, Supplier<T> work) {
        if (tracer == null || propagator == null) {
            return work.get();
        }
        Span.Builder builder = tracer.spanBuilder().name(name);
        TraceContext current = tracer.currentTraceContext().context();
        if (current != null) {
            builder.setParent(current);
        }
        TraceContext stored = parse(traceparent);
        if (stored != null) {
            builder.addLink(new Link(stored));   // the stored span itself, not a new child of it
        }
        Span span = builder.start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            return work.get();
        } finally {
            span.end();
        }
    }
}
