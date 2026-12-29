package com.ridedispatch.outbox;

import com.ridedispatch.common.events.EventEnvelope;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import com.ridedispatch.common.observability.StoredTraceContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends an event to the outbox. Must run inside the transaction that changed the aggregate, so the change and the
 * event commit — or roll back — together. The aggregate id must be a UUID (it becomes the Kafka key).
 *
 * <p>Expected schema: {@code outbox(position BIGSERIAL PK, event_id UUID UNIQUE, aggregate_id UUID, event_type VARCHAR,
 * payload JSONB, created_at TIMESTAMPTZ, published_at TIMESTAMPTZ, traceparent VARCHAR(64))} with a partial index on
 * unpublished positions.
 */
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final StoredTraceContext traces;

    /** @param traces captures the current trace with each row, so the relay's publish continues it */
    public OutboxWriter(JdbcClient jdbc, JsonMapper json, StoredTraceContext traces) {
        this.jdbc = jdbc;
        this.json = json;
        this.traces = traces;
    }

    public void append(EventEnvelope<?> event) {
        jdbc.sql("INSERT INTO outbox (event_id, aggregate_id, event_type, payload, created_at, traceparent) "
                        + "VALUES (:eventId, :aggregateId, :eventType, CAST(:payload AS jsonb), :createdAt, :traceparent)")
                .param("eventId", event.eventId())
                .param("aggregateId", UUID.fromString(event.aggregateId()))
                .param("eventType", event.eventType())
                .param("payload", json.writeValueAsString(event))
                .param("createdAt", OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                .param("traceparent", traces.capture())
                .update();
    }
}
