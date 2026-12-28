package com.ridedispatch.realtime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ridedispatch.common.events.DriverLocationPing;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.CloseStatus;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * One driver connection. Inbound: {@code {"type":"LOC","lat":..,"lng":..,"heading":..,"speed":..,"ts":<epoch ms>}}.
 * Outbound: pushed notifications (e.g. {@code {"type":"OFFER",...}}, {@code {"type":"OFFER_CLOSED",...}}) and
 * {@code {"type":"ERROR","code":..,"detail":..}} for invalid input.
 *
 * <p>Close codes: 1008 too many invalid messages, 1009 frame too large (Netty), 4001 access token expired
 * (reconnect with a fresh token), 4002 idle timeout.
 */
@Component
class DriverSocketHandler implements WebSocketHandler {

    static final CloseStatus TOKEN_EXPIRED = new CloseStatus(4001, "access token expired");
    static final CloseStatus IDLE = new CloseStatus(4002, "idle timeout");

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Inbound(@Nullable String type, @Nullable Double lat, @Nullable Double lng, @Nullable Double heading,
            @Nullable Double speed, @Nullable Long ts) {
    }

    private static final Logger log = LoggerFactory.getLogger(DriverSocketHandler.class);

    private final PingPublisher publisher;
    private final ConnectionRegistry connections;
    private final RealtimeProperties properties;
    private final RealtimeMetrics metrics;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    DriverSocketHandler(PingPublisher publisher, ConnectionRegistry connections, RealtimeProperties properties,
            RealtimeMetrics metrics, JsonMapper jsonMapper, Clock clock) {
        this.publisher = publisher;
        this.connections = connections;
        this.properties = properties;
        this.metrics = metrics;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    @Override
    public Mono<Void> handle(WebSocketSession session) {
        return session.getHandshakeInfo().getPrincipal()
                .cast(JwtAuthenticationToken.class)
                .flatMap(auth -> serve(session, auth.getToken()))
                .switchIfEmpty(Mono.defer(() -> session.close(CloseStatus.POLICY_VIOLATION)));
    }

    private Mono<Void> serve(WebSocketSession session, Jwt token) {
        UUID driverId = UUID.fromString(token.getSubject());
        AtomicReference<Instant> lastAccepted = new AtomicReference<>(Instant.EPOCH);
        AtomicInteger invalidCount = new AtomicInteger();
        // Bounded per-socket buffer: a slow client loses pushes (counted), never server memory.
        Sinks.Many<String> outbound = Sinks.many().unicast().onBackpressureBuffer(new java.util.concurrent.ArrayBlockingQueue<>(64));

        Mono<Void> input = session.receive()
                .timeout(properties.idleTimeout())
                .filter(message -> message.getType() == WebSocketMessage.Type.TEXT)
                .concatMap(message -> onText(session, driverId, message.getPayloadAsText(), lastAccepted, invalidCount, outbound))
                .onErrorResume(TimeoutException.class, e -> session.close(IDLE))
                .doFinally(signal -> outbound.tryEmitComplete())
                .then();
        Mono<Void> output = session.send(outbound.asFlux().map(session::textMessage));

        Instant expiresAt = token.getExpiresAt();
        Duration untilExpiry = expiresAt == null ? Duration.ZERO : Duration.between(clock.instant(), expiresAt);
        Mono<Void> expiry = Mono.delay(untilExpiry.isNegative() ? Duration.ZERO : untilExpiry)
                .then(Mono.defer(() -> session.close(TOKEN_EXPIRED)));

        metrics.connections.incrementAndGet();
        connections.register(driverId, outbound);
        log.debug("Driver {} connected", driverId);
        return Mono.firstWithSignal(Mono.when(input, output), expiry)
                .doFinally(signal -> {
                    connections.unregister(driverId, outbound);
                    metrics.connections.decrementAndGet();
                    log.debug("Driver {} disconnected ({})", driverId, signal);
                });
    }

    private Mono<Void> onText(WebSocketSession session, UUID driverId, String text, AtomicReference<Instant> lastAccepted,
            AtomicInteger invalidCount, Sinks.Many<String> outbound) {
        Instant now = clock.instant();
        DriverLocationPing ping;
        try {
            Inbound in = jsonMapper.readValue(text, Inbound.class);
            if (!"LOC".equals(in.type())) {
                return invalid(session, invalidCount, outbound, "UNSUPPORTED_TYPE", "Only LOC messages are accepted.");
            }
            if (in.lat() == null || in.lng() == null) {
                return invalid(session, invalidCount, outbound, "INVALID_MESSAGE", "lat and lng are required.");
            }
            ping = new DriverLocationPing(DriverLocationPing.CURRENT_VERSION, driverId, in.lat(), in.lng(), in.heading(),
                    in.speed(), in.ts() == null ? null : Instant.ofEpochMilli(in.ts()), now);
        } catch (JacksonException | IllegalArgumentException e) {
            return invalid(session, invalidCount, outbound, "INVALID_MESSAGE", "Malformed or out-of-range location message.");
        }
        Instant previous = lastAccepted.get();
        if (Duration.between(previous, now).compareTo(properties.minPingInterval()) < 0) {
            metrics.throttled.increment();
            return Mono.empty();
        }
        lastAccepted.set(now);
        return publisher.publish(ping);
    }

    private Mono<Void> invalid(WebSocketSession session, AtomicInteger invalidCount, Sinks.Many<String> outbound,
            String code, String detail) {
        metrics.invalid.increment();
        outbound.tryEmitNext(jsonMapper.writeValueAsString(Map.of("type", "ERROR", "code", code, "detail", detail)));
        if (invalidCount.incrementAndGet() >= properties.maxInvalidMessages()) {
            return session.close(CloseStatus.POLICY_VIOLATION);
        }
        return Mono.empty();
    }
}
