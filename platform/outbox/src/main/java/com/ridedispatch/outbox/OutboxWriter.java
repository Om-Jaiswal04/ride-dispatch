package com.ridedispatch.outbox;

import com.ridedispatch.common.events.EventEnvelope;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends an event to the outbox. Must run inside the transaction that changed the aggregate, so the change and the
 * event commit — or roll back — together. The aggregate id must be a UUID (it becomes the Kafka key).
 *
 * <p>Expected schema: {@code outbox(position BIGSERIAL PK, event_id UUID UNIQUE, aggregate_id UUID, event_type VARCHAR,
 * payload JSONB, created_at TIMESTAMPTZ, published_at TIMESTAMPTZ)} with a partial index on unpublished positions.
 */
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public OutboxWriter(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void append(EventEnvelope<?> event) {
        jdbc.sql("INSERT INTO outbox (event_id, aggregate_id, event_type, payload, created_at) "
                        + "VALUES (:eventId, :aggregateId, :eventType, CAST(:payload AS jsonb), :createdAt)")
                .param("eventId", event.eventId())
                .param("aggregateId", UUID.fromString(event.aggregateId()))
                .param("eventType", event.eventType())
                .param("payload", json.writeValueAsString(event))
                .param("createdAt", OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                .update();
    }
}
