package com.ridedispatch.gateway;

import java.net.InetSocketAddress;
import java.security.Principal;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.server.reactive.ServerHttpRequest;
import reactor.core.publisher.Mono;

/**
 * Who a rate limit counts against. Authenticated routes: the user (JWT subject) — a rider cannot exceed their bucket
 * by spreading requests over addresses, and riders behind one NAT do not share a bucket. Login/signup: the client
 * address (there is no user yet).
 */
@Configuration(proxyBeanMethods = false)
class RateLimitKeys {

    /** Primary: also the gateway's default key resolver. An unauthenticated request has no key and is refused (403). */
    @Bean
    @Primary
    KeyResolver userKeyResolver() {
        return exchange -> exchange.getPrincipal().map(Principal::getName);
    }

    /**
     * The client's address. {@code X-Forwarded-For} is believed only when the direct peer is a trusted proxy (the same
     * setting the gateway uses for forwarded headers); otherwise any client could pick a fresh bucket per request.
     */
    @Bean
    KeyResolver clientAddressKeyResolver(
            @Value("${spring.cloud.gateway.server.webflux.trusted-proxies:}") String trustedProxies) {
        Pattern trusted = trustedProxies.isBlank() ? null : Pattern.compile(trustedProxies);
        return exchange -> Mono.justOrEmpty(clientAddress(exchange.getRequest(), trusted));
    }

    static String clientAddress(ServerHttpRequest request, Pattern trusted) {
        InetSocketAddress remote = request.getRemoteAddress();
        String peer = remote == null || remote.getAddress() == null ? null : remote.getAddress().getHostAddress();
        String forwarded = request.getHeaders().getFirst("X-Forwarded-For");
        if (peer != null && trusted != null && trusted.matcher(peer).matches() && forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].strip();
        }
        return peer;
    }
}
