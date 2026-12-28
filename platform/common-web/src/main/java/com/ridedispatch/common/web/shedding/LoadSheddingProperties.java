package com.ridedispatch.common.web.shedding;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.web.load-shedding.*}.
 *
 * @param maxConcurrentRequests in-flight requests above this are rejected with 503 + Retry-After
 * @param retryAfterSeconds     hint sent to clients
 * @param exemptPathPrefixes    never shed (health probes must answer, or the orchestrator kills a busy instance)
 */
@ConfigurationProperties("rd.web.load-shedding")
public record LoadSheddingProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("256") int maxConcurrentRequests,
        @DefaultValue("1") int retryAfterSeconds,
        @DefaultValue("/actuator/") List<String> exemptPathPrefixes) {

    public LoadSheddingProperties {
        if (maxConcurrentRequests < 1 || retryAfterSeconds < 0) {
            throw new IllegalArgumentException("invalid rd.web.load-shedding settings");
        }
    }
}
