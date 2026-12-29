package com.ridedispatch.common.observability;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/** Shared observation rules, the stored-trace helper, and the Logback → OpenTelemetry bridge for log export. */
@AutoConfiguration(afterName = {
        "org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration",
        "org.springframework.boot.opentelemetry.autoconfigure.logging.OpenTelemetryLoggingAutoConfiguration",
        "org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration"})
public class ObservabilityAutoConfiguration {

    /**
     * Drops observations that would make one trace per scheduler tick (the outbox relay alone runs 10×/s) and the
     * per-filter Spring Security spans; request, Kafka, Redis and HTTP-client spans remain.
     */
    @Bean
    ObservationPredicate rdQuietObservations() {
        return (name, context) -> !name.equals("tasks.scheduled.execution") && !name.startsWith("spring.security.");
    }

    @Bean
    StoredTraceContext storedTraceContext(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        return new StoredTraceContext(tracer.getIfAvailable(), propagator.getIfAvailable());
    }

    /**
     * Ships Logback events through the OpenTelemetry SDK (to Loki over OTLP), with trace and span ids attached. Installed
     * once all singletons exist (no dependence on auto-configuration ordering); does nothing without an SDK.
     */
    @Bean
    @ConditionalOnClass(OpenTelemetryAppender.class)
    @ConditionalOnProperty(name = "management.logging.export.otlp.enabled", havingValue = "true", matchIfMissing = true)
    SmartInitializingSingleton rdOpenTelemetryLogBridge(ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        return () -> {
            OpenTelemetry openTelemetry = openTelemetryProvider.getIfAvailable();
            if (openTelemetry == null) {
                return;
            }
            ch.qos.logback.classic.LoggerContext context = (ch.qos.logback.classic.LoggerContext) org.slf4j.LoggerFactory.getILoggerFactory();
            ch.qos.logback.classic.Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            if (root.getAppender("rd-otel") == null) {
                OpenTelemetryAppender appender = new OpenTelemetryAppender();
                appender.setName("rd-otel");
                appender.setContext(context);
                appender.setMdcAttributesIncluded("*");
                appender.start();
                root.addAppender(appender);
            }
            OpenTelemetryAppender.install(openTelemetry);
        };
    }
}
