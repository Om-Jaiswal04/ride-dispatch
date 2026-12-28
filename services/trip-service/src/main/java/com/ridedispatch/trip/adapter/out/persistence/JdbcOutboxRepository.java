package com.ridedispatch.trip.adapter.out.persistence;

import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.trip.application.OutboxRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcOutboxRepository implements OutboxRepository {

    private final JdbcClient jdbc;
    private final JsonMapper jsonMapper;

    JdbcOutboxRepository(JdbcClient jdbc, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void append(EventEnvelope<?> event) {
        jdbc.sql("INSERT INTO outbox (event_id, aggregate_id, event_type, payload, created_at) "
                        + "VALUES (:eventId, :aggregateId, :eventType, CAST(:payload AS jsonb), :createdAt)")
                .param("eventId", event.eventId())
                .param("aggregateId", UUID.fromString(event.aggregateId()))
                .param("eventType", event.eventType())
                .param("payload", jsonMapper.writeValueAsString(event))
                .param("createdAt", OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                .update();
    }
}
