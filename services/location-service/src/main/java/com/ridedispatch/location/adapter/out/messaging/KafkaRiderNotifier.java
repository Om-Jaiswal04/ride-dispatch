package com.ridedispatch.location.adapter.out.messaging;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.events.Notification;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.location.application.RiderNotifier;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes {@code DRIVER_LOCATION} to {@link Topics#NOTIFICATIONS} (key: rider id, so one rider's updates stay in
 * order); realtime-gateway forwards it to the rider's socket. Fire-and-forget: no outbox, because the next ping
 * supersedes a lost one within seconds.
 */
@Component
class KafkaRiderNotifier implements RiderNotifier {

    private static final Logger log = LoggerFactory.getLogger(KafkaRiderNotifier.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;

    KafkaRiderNotifier(KafkaTemplate<String, String> kafka, JsonMapper json) {
        this.kafka = kafka;
        this.json = json;
    }

    @Override
    public void driverLocation(UUID riderId, UUID tripId, UUID driverId, GeoPoint position, @Nullable Double heading, Instant at) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "DRIVER_LOCATION");
        message.put("tripId", tripId.toString());
        message.put("driverId", driverId.toString());
        message.put("lat", position.lat());
        message.put("lng", position.lng());
        if (heading != null) {
            message.put("heading", heading);
        }
        message.put("at", at.toString());
        String value = json.writeValueAsString(new Notification(riderId, message));
        kafka.send(Topics.NOTIFICATIONS, riderId.toString(), value).whenComplete((result, error) -> {
            if (error != null) {
                log.debug("Driver location for rider {} not published: {}", riderId, error.toString());
            }
        });
    }
}
