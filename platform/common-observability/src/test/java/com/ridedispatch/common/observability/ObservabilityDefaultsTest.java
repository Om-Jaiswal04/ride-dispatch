package com.ridedispatch.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class ObservabilityDefaultsTest {

    private StandardEnvironment environment(Map<String, Object> given) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("given", given));
        new ObservabilityDefaults().postProcessEnvironment(env, new SpringApplication());
        return env;
    }

    @Test
    void withoutEndpointsNothingIsExportedButTracingAndKafkaPropagationAreOn() {
        StandardEnvironment env = environment(Map.of());
        assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isEqualTo("false");
        assertThat(env.getProperty("management.logging.export.otlp.enabled")).isEqualTo("false");
        assertThat(env.getProperty("management.otlp.metrics.export.enabled")).isEqualTo("false");
        assertThat(env.getProperty("spring.kafka.listener.observation-enabled")).isEqualTo("true");
        assertThat(env.getProperty("management.tracing.sampling.probability")).isEqualTo("1.0");
    }

    @Test
    void endpointsFromTheEnvironmentTurnExportOnAndServicesCanOverrideAnything() {
        StandardEnvironment env = environment(Map.of("RD_OTLP_TRACES_ENDPOINT", "http://localhost:4318/v1/traces",
                "RD_OTLP_LOGS_ENDPOINT", "http://localhost:3100/otlp/v1/logs", "management.tracing.sampling.probability", "0.1"));
        assertThat(env.getProperty("management.opentelemetry.tracing.export.otlp.endpoint")).isEqualTo("http://localhost:4318/v1/traces");
        assertThat(env.getProperty("management.opentelemetry.logging.export.otlp.endpoint")).isEqualTo("http://localhost:3100/otlp/v1/logs");
        assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isNull();
        assertThat(env.getProperty("management.tracing.sampling.probability")).as("lowest precedence").isEqualTo("0.1");
    }
}
