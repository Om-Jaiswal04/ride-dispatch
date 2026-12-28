package com.ridedispatch.realtime;

import com.ridedispatch.common.events.Notification;
import com.ridedispatch.common.events.Topics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every realtime-gateway node consumes ALL notifications (a consumer group per node: broadcast) and forwards the ones
 * for users connected to it. Simple and correct for tens of nodes; at larger scale, a connection registry
 * (user → node) and per-node channels avoid every node reading everything (Phase 8).
 */
@Component
class NotificationListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationListener.class);

    private final ConnectionRegistry connections;
    private final JsonMapper json;

    NotificationListener(ConnectionRegistry connections, JsonMapper json) {
        this.connections = connections;
        this.json = json;
    }

    @KafkaListener(topics = Topics.NOTIFICATIONS, groupId = "realtime-gateway-#{T(java.util.UUID).randomUUID()}",
            properties = "auto.offset.reset=latest")
    void onNotification(ConsumerRecord<String, String> record) {
        try {
            Notification notification = json.readValue(record.value(), Notification.class);
            connections.push(notification.userId(), json.writeValueAsString(notification.message()));
        } catch (RuntimeException e) {
            log.warn("Dropping malformed notification at offset {}: {}", record.offset(), e.getMessage());
        }
    }
}
