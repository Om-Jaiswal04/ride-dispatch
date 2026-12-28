package com.ridedispatch.dispatch.adapter.out.messaging;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.events.Notification;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.dispatch.application.Notifier;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes driver notifications to {@link Topics#NOTIFICATIONS} (key: driver id); realtime-gateway forwards them to
 * the driver's socket. Best effort and fire-and-forget: a lost push is covered by GET /api/v1/offers/current and by
 * the offer timing out.
 */
@Component
class KafkaNotifier implements Notifier {

    private static final Logger log = LoggerFactory.getLogger(KafkaNotifier.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;

    KafkaNotifier(KafkaTemplate<String, String> kafka, JsonMapper json) {
        this.kafka = kafka;
        this.json = json;
    }

    @Override
    public void offer(UUID driverId, UUID offerId, UUID tripId, GeoPoint pickup, VehicleType vehicleType, double distanceMeters,
            Instant expiresAt) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "OFFER");
        message.put("offerId", offerId.toString());
        message.put("tripId", tripId.toString());
        message.put("pickup", Map.of("lat", pickup.lat(), "lng", pickup.lng()));
        message.put("vehicleType", vehicleType.name());
        message.put("distanceMeters", Math.round(distanceMeters));
        message.put("expiresAt", expiresAt.toString());
        send(driverId, message);
    }

    @Override
    public void offerClosed(UUID driverId, UUID offerId, String reason) {
        send(driverId, Map.of("type", "OFFER_CLOSED", "offerId", offerId.toString(), "reason", reason));
    }

    private void send(UUID driverId, Map<String, Object> message) {
        String value = json.writeValueAsString(new Notification(driverId, message));
        kafka.send(Topics.NOTIFICATIONS, driverId.toString(), value).whenComplete((result, error) -> {
            if (error != null) {
                log.warn("Notification to {} not published: {}", driverId, error.toString());
            }
        });
    }
}
