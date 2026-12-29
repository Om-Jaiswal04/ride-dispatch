package com.ridedispatch.payment.adapter.in.messaging;

import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.payment.application.PaymentIntents;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Trip outcomes → payment intents. Only database work happens here (the provider is called by the worker), so the
 * consumer never stalls on the provider. Malformed records are dead-lettered by the error handler.
 */
@Component
class TripEventsListener {

    private final PaymentIntents intents;
    private final JsonMapper json;

    TripEventsListener(PaymentIntents intents, JsonMapper json) {
        this.intents = intents;
        this.json = json;
    }

    @KafkaListener(topics = Topics.TRIP_EVENTS)
    void onEvent(ConsumerRecord<String, String> record) {
        JsonNode envelope = json.readTree(record.value());
        UUID eventId = UUID.fromString(envelope.path("eventId").asString());
        JsonNode payload = envelope.path("payload");
        switch (envelope.path("eventType").asString()) {
            case TripEvents.REQUESTED -> {
                TripEvents.TripRequested e = json.treeToValue(payload, TripEvents.TripRequested.class);
                intents.rideRequested(eventId, e.tripId(), e.riderId(), Money.of(e.estimatedFare(), e.currency()));
            }
            case TripEvents.COMPLETED -> {
                TripEvents.TripCompleted e = json.treeToValue(payload, TripEvents.TripCompleted.class);
                intents.rideCompleted(eventId, e.tripId(), e.riderId(), Money.of(e.finalFare(), e.currency()));
            }
            case TripEvents.CANCELLED -> {
                TripEvents.TripCancelled e = json.treeToValue(payload, TripEvents.TripCancelled.class);
                Money fee = e.cancellationFee() == null || e.currency() == null ? null : Money.of(e.cancellationFee(), e.currency());
                intents.rideCancelled(eventId, e.tripId(), e.riderId(), fee);
            }
            case TripEvents.NO_DRIVER_FOUND -> {
                TripEvents.TripNoDriverFound e = json.treeToValue(payload, TripEvents.TripNoDriverFound.class);
                intents.noDriverFound(eventId, e.tripId());
            }
            default -> {
                // assigned / arrived / started / returned-to-search: nothing changes for the money
            }
        }
    }
}
