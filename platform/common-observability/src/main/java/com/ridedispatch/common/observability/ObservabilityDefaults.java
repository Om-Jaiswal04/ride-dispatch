package com.ridedispatch.common.observability;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * One place for every service's tracing defaults, added with the lowest precedence (any service, profile or
 * environment variable can override them):
 * <ul>
 *   <li>sample everything (local scale; production would lower {@code management.tracing.sampling.probability});</li>
 *   <li>propagate over Kafka (producer and listener observations);</li>
 *   <li>no OTLP <em>metrics</em> push — Prometheus scrapes;</li>
 *   <li>export traces / logs only when {@code RD_OTLP_TRACES_ENDPOINT} / {@code RD_OTLP_LOGS_ENDPOINT} are set, so tests
 *       and plain local runs never try to reach a collector (spans and trace ids in logs still work).</li>
 * </ul>
 */
public class ObservabilityDefaults implements EnvironmentPostProcessor, Ordered {

    static final String SOURCE = "rdObservabilityDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        Map<String, Object> defaults = new HashMap<>();
        defaults.put("management.tracing.sampling.probability", "1.0");
        defaults.put("management.otlp.metrics.export.enabled", "false");
        defaults.put("spring.kafka.template.observation-enabled", "true");
        defaults.put("spring.kafka.listener.observation-enabled", "true");
        String traces = env.getProperty("RD_OTLP_TRACES_ENDPOINT", "");
        if (traces.isBlank()) {
            defaults.put("management.tracing.export.otlp.enabled", "false");
        } else {
            defaults.put("management.opentelemetry.tracing.export.otlp.endpoint", traces);
        }
        String logs = env.getProperty("RD_OTLP_LOGS_ENDPOINT", "");
        if (logs.isBlank()) {
            defaults.put("management.logging.export.otlp.enabled", "false");
        } else {
            defaults.put("management.opentelemetry.logging.export.otlp.endpoint", logs);
        }
        env.getPropertySources().addLast(new MapPropertySource(SOURCE, defaults));
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
