package com.ridedispatch.dispatch.adapter.in.messaging;

import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.dispatch.application.DispatchService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumes trip lifecycle events (keyed by trip id: one trip's events arrive in order). Routing uses the envelope's
 * {@code eventType} before decoding the payload. Every handler is idempotent, because delivery is at-least-once.
 */
@Component
class TripEventsListener {

    private static final Logger log = LoggerFactory.getLogger(TripEventsListener.class);

    private final DispatchService dispatch;
    private final JsonMapper json;

    TripEventsListener(DispatchService dispatch, JsonMapper json) {
        this.dispatch = dispatch;
        this.json = json;
    }

    @KafkaListener(topics = Topics.TRIP_EVENTS)
    void onEvent(ConsumerRecord<String, String> record) {
        JsonNode envelope = json.readTree(record.value());
        String type = envelope.path("eventType").asString();
        JsonNode payload = envelope.path("payload");
        switch (type) {
            case TripEvents.REQUESTED -> dispatch.onTripRequested(json.treeToValue(payload, TripEvents.TripRequested.class));
            case TripEvents.CANCELLED -> dispatch.onTripCancelled(json.treeToValue(payload, TripEvents.TripCancelled.class));
            case TripEvents.DRIVER_ASSIGNED -> dispatch.onDriverAssigned(json.treeToValue(payload, TripEvents.TripDriverAssigned.class));
            case TripEvents.COMPLETED -> dispatch.onTripCompleted(json.treeToValue(payload, TripEvents.TripCompleted.class));
            case TripEvents.RETURNED_TO_SEARCHING ->
                    dispatch.onReturnedToSearching(json.treeToValue(payload, TripEvents.TripReturnedToSearching.class));
            default -> log.trace("Ignoring {} for trip {}", type, record.key());
        }
    }
}
