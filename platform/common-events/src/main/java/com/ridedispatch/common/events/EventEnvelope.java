package com.ridedispatch.common.events;

import com.ridedispatch.common.domain.Ids;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The wrapper every Kafka event travels in.
 *
 * <ul>
 *   <li>{@code eventId} — globally unique (UUIDv7); consumers de-duplicate on it (inbox pattern).</li>
 *   <li>{@code eventType} + {@code schemaVersion} — let consumers route and evolve. Changes within a version are
 *       additive only; a breaking change means a new {@code .vN} topic.</li>
 *   <li>{@code aggregateId} — also used as the Kafka record key, so all events for one aggregate (e.g. a trip)
 *       land on one partition and are consumed in order.</li>
 * </ul>
 *
 * Trace context ({@code traceparent}) travels in Kafka record headers, not in the envelope — see {@link EventHeaders}.
 */
public record EventEnvelope<T>(
        UUID eventId,
        String eventType,
        int schemaVersion,
        String aggregateId,
        Instant occurredAt,
        String producer,
        T payload) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        requireNonBlank(eventType, "eventType");
        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion must be >= 1 but was " + schemaVersion);
        }
        requireNonBlank(aggregateId, "aggregateId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        requireNonBlank(producer, "producer");
        Objects.requireNonNull(payload, "payload");
    }

    /** Creates a new envelope with a fresh UUIDv7 id and the current time from {@code clock}. */
    public static <T> EventEnvelope<T> create(
            String eventType, int schemaVersion, String aggregateId, String producer, T payload, Clock clock) {
        return new EventEnvelope<>(
                Ids.newId(clock), eventType, schemaVersion, aggregateId, clock.instant(), producer, payload);
    }

    private static void requireNonBlank(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
