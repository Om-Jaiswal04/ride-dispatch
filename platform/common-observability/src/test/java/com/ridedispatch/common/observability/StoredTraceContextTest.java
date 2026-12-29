package com.ridedispatch.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

@SuppressWarnings("try")   // span scopes are used for their effect
class StoredTraceContextTest {

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final SdkTracerProvider provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build();
    private final OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider)
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance())).build();
    private final OtelTracer tracer = new OtelTracer(sdk.getTracer("test"), new OtelCurrentTraceContext(), event -> { });
    private final StoredTraceContext stored = new StoredTraceContext(tracer, new OtelPropagator(sdk.getPropagators(), sdk.getTracer("test")));

    @AfterEach
    void close() {
        provider.close();
    }

    private SpanData span(String name) {
        return spans.getFinishedSpanItems().stream().filter(s -> s.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void work_resumed_from_storage_continues_the_same_trace() {
        Span request = tracer.nextSpan().name("POST /rides").start();
        String traceparent;
        try (var scope = tracer.withSpan(request)) {
            traceparent = stored.capture();
        } finally {
            request.end();
        }
        // flags: 01 = sampled; OTel also sets W3C level-2's "random trace id" bit (02)
        assertThat(traceparent).matches("00-" + request.context().traceId() + "-" + request.context().spanId() + "-0[13]");

        String inside = stored.continueAs(traceparent, "outbox publish", () -> tracer.currentSpan().context().traceId());

        SpanData publish = span("outbox publish");
        assertThat(inside).isEqualTo(request.context().traceId());
        assertThat(publish.getTraceId()).isEqualTo(request.context().traceId());
        assertThat(publish.getParentSpanId()).isEqualTo(request.context().spanId());
    }

    @Test
    void a_related_request_gets_its_own_trace_linked_to_the_stored_one() {
        Span ride = tracer.nextSpan().name("ride").start();
        String traceparent;
        try (var scope = tracer.withSpan(ride)) {
            traceparent = stored.capture();
        } finally {
            ride.end();
        }

        stored.linkedTo(traceparent, "accept offer", () -> null);

        SpanData accept = span("accept offer");
        assertThat(accept.getTraceId()).isNotEqualTo(ride.context().traceId());
        assertThat(accept.getLinks()).singleElement().satisfies(link -> {
            assertThat(link.getSpanContext().getTraceId()).isEqualTo(ride.context().traceId());
            assertThat(link.getSpanContext().getSpanId()).isEqualTo(ride.context().spanId());
        });
        assertThat(spans.getFinishedSpanItems()).extracting(SpanData::getName).as("the helper span used to read the link is not exported")
                .containsExactlyInAnyOrder("ride", "accept offer");
    }

    @Test
    void without_a_stored_context_or_a_tracer_work_still_runs() {
        assertThat(stored.capture()).as("no current span").isNull();
        assertThat(stored.continueAs(null, "root", () -> 42)).isEqualTo(42);
        assertThat(span("root").getParentSpanId()).isEqualTo("0000000000000000");
        assertThat(StoredTraceContext.noop().capture()).isNull();
        assertThat(StoredTraceContext.noop().continueAs("00-abc", "x", () -> "ran")).isEqualTo("ran");
        assertThat(StoredTraceContext.noop().linkedTo(null, "x", () -> List.of())).isEmpty();
    }
}
