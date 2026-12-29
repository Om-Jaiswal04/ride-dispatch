package com.ridedispatch.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.logging.OpenTelemetryLoggingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Regression: the bridge once silently never installed (a bean condition evaluated before the SDK bean existed). */
class LogBridgeAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
            OpenTelemetrySdkAutoConfiguration.class, OpenTelemetryLoggingAutoConfiguration.class, ObservabilityAutoConfiguration.class));

    private static Logger root() {
        return ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    }

    @AfterEach
    void detach() {
        root().detachAppender("rd-otel");
    }

    @Test
    void theOpenTelemetryAppenderIsAttachedWhenLogExportIsOn() {
        runner.withPropertyValues("management.logging.export.otlp.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(root().getAppender("rd-otel")).isNotNull();
        });
    }

    @Test
    void nothingIsAttachedWhenLogExportIsOff() {
        runner.withPropertyValues("management.logging.export.otlp.enabled=false").run(context ->
                assertThat(root().getAppender("rd-otel")).isNull());
    }
}
