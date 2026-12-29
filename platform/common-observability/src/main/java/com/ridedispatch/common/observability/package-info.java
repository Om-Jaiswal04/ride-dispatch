/**
 * Observability shared by every service: OpenTelemetry tracing through Micrometer, W3C propagation over HTTP and
 * Kafka, OTLP export of traces (Tempo) and logs (Loki) when an endpoint is configured, and trace-context helpers for
 * work that resumes later from storage (the outbox, dispatch sessions).
 */
@NullMarked
package com.ridedispatch.common.observability;

import org.jspecify.annotations.NullMarked;
