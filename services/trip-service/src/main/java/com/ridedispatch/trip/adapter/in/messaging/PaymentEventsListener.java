package com.ridedispatch.trip.adapter.in.messaging;

import com.ridedispatch.common.events.PaymentEvents;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.trip.application.PaymentOutcomes;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** payment.events.v1 → the trip (key: trip id, so one trip's payment events arrive in order). */
@Component
class PaymentEventsListener {

    private final PaymentOutcomes outcomes;
    private final JsonMapper json;

    PaymentEventsListener(PaymentOutcomes outcomes, JsonMapper json) {
        this.outcomes = outcomes;
        this.json = json;
    }

    @KafkaListener(topics = Topics.PAYMENT_EVENTS)
    void onEvent(ConsumerRecord<String, String> record) {
        JsonNode envelope = json.readTree(record.value());
        JsonNode payload = envelope.path("payload");
        UUID tripId = UUID.fromString(payload.path("tripId").asString());
        switch (envelope.path("eventType").asString()) {
            case PaymentEvents.AUTHORIZED -> outcomes.authorized(tripId);
            case PaymentEvents.CAPTURED -> outcomes.captured(tripId);
            case PaymentEvents.VOIDED -> outcomes.voided(tripId);
            case PaymentEvents.FAILED -> outcomes.failed(tripId, payload.path("stage").asString(), payload.path("reason").asString("unknown"));
            default -> {
                // newer event types: ignore (additive schema changes)
            }
        }
    }
}
