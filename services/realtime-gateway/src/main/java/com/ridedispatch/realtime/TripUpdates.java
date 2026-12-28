package com.ridedispatch.realtime;

import com.ridedispatch.common.events.TripEvents;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Turns a trip lifecycle event (an {@code EventEnvelope} from {@code trip.events.v1}) into the {@code TRIP_UPDATE}
 * pushed to the trip's rider and driver. Fields are copied from an explicit allow-list, never forwarded wholesale,
 * so nothing added to an event later leaks to clients by accident. Unknown event types are ignored (consumers must
 * tolerate additive schema changes).
 */
final class TripUpdates {

    /** A message and the users it goes to. */
    record Push(Set<UUID> recipients, Map<String, Object> message) {
    }

    private static final Map<String, String> STATUS_AFTER = Map.of(
            TripEvents.REQUESTED, "SEARCHING",
            TripEvents.DRIVER_ASSIGNED, "DRIVER_ASSIGNED",
            TripEvents.RETURNED_TO_SEARCHING, "SEARCHING",
            TripEvents.DRIVER_ARRIVED, "DRIVER_ARRIVED",
            TripEvents.STARTED, "IN_PROGRESS",
            TripEvents.COMPLETED, "COMPLETED",
            TripEvents.CANCELLED, "CANCELLED",
            TripEvents.NO_DRIVER_FOUND, "NO_DRIVER_FOUND");

    private TripUpdates() {
    }

    static Optional<Push> from(JsonNode envelope) {
        String eventType = envelope.path("eventType").asString("");
        String status = STATUS_AFTER.get(eventType);
        JsonNode payload = envelope.path("payload");
        if (status == null || !payload.isObject()) {
            return Optional.empty();
        }
        Set<UUID> recipients = new LinkedHashSet<>();
        addUser(recipients, payload, "riderId");
        addUser(recipients, payload, "driverId");
        addUser(recipients, payload, "previousDriverId");   // the driver who handed the trip back
        if (recipients.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "TRIP_UPDATE");
        message.put("tripId", envelope.path("aggregateId").asString());
        message.put("event", eventType);
        message.put("status", status);
        message.put("at", envelope.path("occurredAt").asString());
        copyText(payload, message, "driverId");
        copyText(payload, message, "finalFare");
        copyText(payload, message, "currency");
        copyText(payload, message, "cancelledBy");
        return Optional.of(new Push(recipients, message));
    }

    private static void addUser(Set<UUID> recipients, JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (value.isString()) {
            try {
                recipients.add(UUID.fromString(value.asString()));
            } catch (IllegalArgumentException ignored) {
                // not a user id: nobody to push to
            }
        }
    }

    private static void copyText(JsonNode payload, Map<String, Object> message, String field) {
        JsonNode value = payload.path(field);
        if (value.isString()) {
            message.put(field, value.asString());
        }
    }
}
