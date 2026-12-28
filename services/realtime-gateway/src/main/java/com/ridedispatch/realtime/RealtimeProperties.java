package com.ridedispatch.realtime;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.realtime.*} and the shared {@code rd.security.jwt.*} values.
 *
 * @param minPingInterval pings arriving faster than this on one connection are dropped (clients send every ~4 s)
 * @param idleTimeout     a connection that sends nothing for this long is closed
 * @param maxFrameBytes   larger frames close the connection (1009) — pings are ~150 bytes
 * @param maxInvalidMessages invalid messages tolerated per connection before it is closed (1008)
 */
@ConfigurationProperties("rd.realtime")
record RealtimeProperties(
        @DefaultValue("1s") Duration minPingInterval,
        @DefaultValue("60s") Duration idleTimeout,
        @DefaultValue("4096") int maxFrameBytes,
        @DefaultValue("10") int maxInvalidMessages,
        @DefaultValue Jwt jwt) {

    record Jwt(
            URI jwkSetUri,
            @DefaultValue("https://user-service.ride-dispatch.internal") String issuer,
            @DefaultValue("ride-dispatch") String audience) {
    }
}
