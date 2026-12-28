package com.ridedispatch.common.security;

import java.net.URI;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.security.*} settings.
 *
 * @param jwkSetUri   where to fetch signing keys; may be omitted only by a service that defines its own
 *                    {@code JwtDecoder} (user-service, which owns the keys)
 * @param issuer      required {@code iss} claim
 * @param audience    required entry in the {@code aud} claim
 * @param publicPaths Ant-style paths reachable without a token (health checks, login, JWKS, ...)
 */
@ConfigurationProperties("rd.security.jwt")
public record RdJwtProperties(
        @Nullable URI jwkSetUri,
        @DefaultValue("https://user-service.ride-dispatch.internal") String issuer,
        @DefaultValue("ride-dispatch") String audience,
        @DefaultValue({"/actuator/health/**", "/actuator/info", "/actuator/prometheus", "/error"}) List<String> publicPaths) {
}
