package com.ridedispatch.realtime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ridedispatch.common.events.DriverLocationPing;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code /ws/driver}. Inbound: {@code {"type":"LOC","lat":..,"lng":..,"heading":..,"speed":..,"ts":<epoch ms>}}
 * (at most one per {@code minPingInterval}; faster ones are dropped) and PING. Outbound: pushed notifications
 * ({@code OFFER}, {@code OFFER_CLOSED}, {@code TRIP_UPDATE}), PONG, and {@code ERROR} frames for invalid input.
 */
@Component
class DriverSocketHandler extends UserSocketHandler {

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Inbound(@Nullable String type, @Nullable Double lat, @Nullable Double lng, @Nullable Double heading,
            @Nullable Double speed, @Nullable Long ts) {
    }

    private final PingPublisher publisher;

    DriverSocketHandler(PingPublisher publisher, ConnectionRegistry connections, RealtimeProperties properties,
            RealtimeMetrics metrics, JsonMapper json, Clock clock) {
        super("Driver", metrics.driverConnections, connections, properties, metrics, json, clock);
        this.publisher = publisher;
    }

    @Override
    protected Mono<Void> onMessage(Connection connection, String type, JsonNode message) {
        if (!"LOC".equals(type)) {
            return invalid(connection, "UNSUPPORTED_TYPE", "Only LOC and PING messages are accepted.");
        }
        Instant now = clock.instant();
        DriverLocationPing ping;
        try {
            Inbound in = json.treeToValue(message, Inbound.class);
            if (in.lat() == null || in.lng() == null) {
                return invalid(connection, "INVALID_MESSAGE", "lat and lng are required.");
            }
            ping = new DriverLocationPing(DriverLocationPing.CURRENT_VERSION, connection.userId, in.lat(), in.lng(),
                    in.heading(), in.speed(), in.ts() == null ? null : Instant.ofEpochMilli(in.ts()), now);
        } catch (JacksonException | IllegalArgumentException e) {
            return invalid(connection, "INVALID_MESSAGE", "Malformed or out-of-range location message.");
        }
        Instant previous = connection.lastAccepted.get();
        if (Duration.between(previous, now).compareTo(properties.minPingInterval()) < 0) {
            metrics.throttled.increment();
            return Mono.empty();
        }
        connection.lastAccepted.set(now);
        return publisher.publish(ping);
    }
}
