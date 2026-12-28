package com.ridedispatch.realtime;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Sinks;

/**
 * The sockets connected to THIS node, by user. A user may hold several sockets (e.g. a reconnect overlapping the old
 * connection); a push goes to all of them.
 */
@Component
class ConnectionRegistry {

    private final Map<UUID, Set<Sinks.Many<String>>> sockets = new ConcurrentHashMap<>();
    private final Counter delivered;
    private final Counter notConnected;
    private final Counter droppedSlowClient;

    ConnectionRegistry(MeterRegistry meters) {
        this.delivered = notifications(meters, "delivered");
        this.notConnected = notifications(meters, "not_connected_here");
        this.droppedSlowClient = notifications(meters, "dropped_slow_client");
    }

    private static Counter notifications(MeterRegistry meters, String outcome) {
        return Counter.builder("rd.ws.notifications").tag("outcome", outcome).register(meters);
    }

    void register(UUID userId, Sinks.Many<String> outbound) {
        sockets.computeIfAbsent(userId, id -> ConcurrentHashMap.newKeySet()).add(outbound);
    }

    void unregister(UUID userId, Sinks.Many<String> outbound) {
        sockets.computeIfPresent(userId, (id, set) -> {
            set.remove(outbound);
            return set.isEmpty() ? null : set;
        });
    }

    /** Pushes to the user's sockets on this node; other nodes handle their own sockets (every node sees every message). */
    void push(UUID userId, String message) {
        Set<Sinks.Many<String>> targets = sockets.get(userId);
        if (targets == null || targets.isEmpty()) {
            notConnected.increment();
            return;
        }
        for (Sinks.Many<String> sink : targets) {
            if (sink.tryEmitNext(message).isSuccess()) {
                delivered.increment();
            } else {
                droppedSlowClient.increment();
            }
        }
    }

    int connectedUsers() {
        return sockets.size();
    }
}
