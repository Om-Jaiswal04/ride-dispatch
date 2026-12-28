package com.ridedispatch.realtime;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.reactive.socket.CloseStatus;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lifecycle every authenticated socket shares: the user comes from the JWT checked at the upgrade; pushes for
 * the user flow through a bounded per-socket buffer; the socket closes when the token expires, when nothing arrives
 * for {@code idleTimeout}, or after too many invalid messages. {@code {"type":"PING"}} is answered with
 * {@code {"type":"PONG"}} on every socket, so a client with nothing else to send keeps its connection alive.
 *
 * <p>Close codes: 1008 too many invalid messages, 1009 frame too large (Netty), 4001 access token expired
 * (reconnect with a fresh token), 4002 idle timeout.
 */
abstract class UserSocketHandler implements WebSocketHandler {

    static final CloseStatus TOKEN_EXPIRED = new CloseStatus(4001, "access token expired");
    static final CloseStatus IDLE = new CloseStatus(4002, "idle timeout");

    /** Per-socket state. {@code lastAccepted} is for handlers that rate-limit a message type. */
    static final class Connection {
        final WebSocketSession session;
        final UUID userId;
        final Sinks.Many<String> outbound;
        final AtomicInteger invalidCount = new AtomicInteger();
        final AtomicReference<Instant> lastAccepted = new AtomicReference<>(Instant.EPOCH);

        Connection(WebSocketSession session, UUID userId, Sinks.Many<String> outbound) {
            this.session = session;
            this.userId = userId;
            this.outbound = outbound;
        }
    }

    private static final Logger log = LoggerFactory.getLogger(UserSocketHandler.class);
    private static final String PONG = "{\"type\":\"PONG\"}";

    private final String role;
    private final AtomicInteger openConnections;
    protected final ConnectionRegistry connections;
    protected final RealtimeProperties properties;
    protected final RealtimeMetrics metrics;
    protected final JsonMapper json;
    protected final Clock clock;

    protected UserSocketHandler(String role, AtomicInteger openConnections, ConnectionRegistry connections,
            RealtimeProperties properties, RealtimeMetrics metrics, JsonMapper json, Clock clock) {
        this.role = role;
        this.openConnections = openConnections;
        this.connections = connections;
        this.properties = properties;
        this.metrics = metrics;
        this.json = json;
        this.clock = clock;
    }

    /** Handles one valid JSON object whose {@code type} is not PING. */
    protected abstract Mono<Void> onMessage(Connection connection, String type, JsonNode message);

    @Override
    public final Mono<Void> handle(WebSocketSession session) {
        return session.getHandshakeInfo().getPrincipal()
                .cast(JwtAuthenticationToken.class)
                .flatMap(auth -> serve(session, auth.getToken()))
                .switchIfEmpty(Mono.defer(() -> session.close(CloseStatus.POLICY_VIOLATION)));
    }

    private Mono<Void> serve(WebSocketSession session, Jwt token) {
        // Bounded per-socket buffer: a slow client loses pushes (counted), never server memory.
        Connection connection = new Connection(session, UUID.fromString(token.getSubject()),
                Sinks.many().unicast().onBackpressureBuffer(new ArrayBlockingQueue<>(64)));

        // Idle detection is a watchdog that restarts on every inbound message, NOT a timeout() on receive():
        // cancelling the inbound stream makes Reactor Netty close the connection itself (status 1005), racing the
        // explicit 4002 close. Like token expiry, the watchdog closes with its status first; only then is the rest
        // cancelled.
        Sinks.Many<Boolean> activity = Sinks.many().unicast().onBackpressureBuffer();
        Mono<Void> idle = activity.asFlux().startWith(Boolean.TRUE)
                .switchMap(any -> Mono.delay(properties.idleTimeout()))
                .next()
                .then(Mono.defer(() -> session.close(IDLE)));

        Mono<Void> input = session.receive()
                .doOnNext(message -> activity.tryEmitNext(Boolean.TRUE))
                .filter(message -> message.getType() == WebSocketMessage.Type.TEXT)
                .concatMap(message -> onText(connection, message.getPayloadAsText()))
                .doFinally(signal -> connection.outbound.tryEmitComplete())
                .then();
        Mono<Void> output = session.send(connection.outbound.asFlux().map(session::textMessage));

        Instant expiresAt = token.getExpiresAt();
        Duration untilExpiry = expiresAt == null ? Duration.ZERO : Duration.between(clock.instant(), expiresAt);
        Mono<Void> expiry = Mono.delay(untilExpiry.isNegative() ? Duration.ZERO : untilExpiry)
                .then(Mono.defer(() -> session.close(TOKEN_EXPIRED)));

        openConnections.incrementAndGet();
        connections.register(connection.userId, connection.outbound);
        log.debug("{} {} connected", role, connection.userId);
        return Mono.firstWithSignal(Mono.when(input, output), expiry, idle)
                .doFinally(signal -> {
                    connections.unregister(connection.userId, connection.outbound);
                    openConnections.decrementAndGet();
                    log.debug("{} {} disconnected ({})", role, connection.userId, signal);
                });
    }

    private Mono<Void> onText(Connection connection, String text) {
        JsonNode message;
        try {
            message = json.readTree(text);
        } catch (JacksonException e) {
            return invalid(connection, "INVALID_MESSAGE", "Messages must be JSON objects.");
        }
        if (message == null || !message.isObject()) {
            return invalid(connection, "INVALID_MESSAGE", "Messages must be JSON objects.");
        }
        String type = message.path("type").asString("");
        if ("PING".equals(type)) {
            connection.outbound.tryEmitNext(PONG);
            return Mono.empty();
        }
        return onMessage(connection, type, message);
    }

    protected final Mono<Void> invalid(Connection connection, String code, String detail) {
        metrics.invalid.increment();
        connection.outbound.tryEmitNext(json.writeValueAsString(Map.of("type", "ERROR", "code", code, "detail", detail)));
        if (connection.invalidCount.incrementAndGet() >= properties.maxInvalidMessages()) {
            return connection.session.close(CloseStatus.POLICY_VIOLATION);
        }
        return Mono.empty();
    }
}
