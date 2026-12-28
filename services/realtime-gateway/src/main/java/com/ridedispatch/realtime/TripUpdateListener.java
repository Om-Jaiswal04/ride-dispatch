package com.ridedispatch.realtime;

import com.ridedispatch.common.events.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pushes trip status changes to the rider's and driver's sockets. Like {@link NotificationListener}, every node reads
 * every event (a consumer group per node) and delivers to the users connected to it; events are keyed by trip, so
 * one trip's updates arrive in order. Reading the domain topic directly, rather than having trip-service also write
 * notifications, keeps one source of truth and adds no write to trip-service's hot path (ADR-0018).
 */
@Component
class TripUpdateListener {

    private static final Logger log = LoggerFactory.getLogger(TripUpdateListener.class);

    private final ConnectionRegistry connections;
    private final JsonMapper json;

    TripUpdateListener(ConnectionRegistry connections, JsonMapper json) {
        this.connections = connections;
        this.json = json;
    }

    @KafkaListener(topics = Topics.TRIP_EVENTS, groupId = "realtime-gateway-trips-#{T(java.util.UUID).randomUUID()}",
            properties = "auto.offset.reset=latest")
    void onTripEvent(ConsumerRecord<String, String> record) {
        try {
            TripUpdates.from(json.readTree(record.value())).ifPresent(push -> {
                String message = json.writeValueAsString(push.message());
                push.recipients().forEach(user -> connections.push(user, message));
            });
        } catch (RuntimeException e) {
            log.warn("Dropping malformed trip event at offset {}: {}", record.offset(), e.getMessage());
        }
    }
}
