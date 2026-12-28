package com.ridedispatch.realtime;

import java.time.Clock;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code /ws/rider}: receive-only. The rider gets {@code TRIP_UPDATE} on every status change of their trip and
 * {@code DRIVER_LOCATION} while a driver is assigned. The only accepted inbound message is PING, which the client
 * sends well inside the idle timeout (e.g. every 25 s) to keep the connection open.
 *
 * <p>Pushes are best effort: after reconnecting, the client re-reads {@code GET /api/v1/rides/{id}} for the
 * current state (that is also the only place the start code is shown).
 */
@Component
class RiderSocketHandler extends UserSocketHandler {

    RiderSocketHandler(ConnectionRegistry connections, RealtimeProperties properties, RealtimeMetrics metrics,
            JsonMapper json, Clock clock) {
        super("Rider", metrics.riderConnections, connections, properties, metrics, json, clock);
    }

    @Override
    protected Mono<Void> onMessage(Connection connection, String type, JsonNode message) {
        return invalid(connection, "UNSUPPORTED_TYPE", "Riders may only send PING.");
    }
}
