package com.ridedispatch.gateway;

import java.net.URI;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Same keys as the services' {@code rd.security.jwt.*}, so one set of values configures every token check. */
@ConfigurationProperties("rd.security.jwt")
record GatewayJwtProperties(
        URI jwkSetUri,
        @DefaultValue("https://user-service.ride-dispatch.internal") String issuer,
        @DefaultValue("ride-dispatch") String audience,
        @DefaultValue({"/actuator/health/**", "/actuator/info", "/actuator/prometheus"}) List<String> publicPaths) {
}
