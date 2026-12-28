package com.ridedispatch.pricing.adapter.in.messaging;

import com.ridedispatch.common.events.Topics;
import com.ridedispatch.pricing.application.SurgeBoard;
import java.math.BigDecimal;
import java.time.Instant;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** surge.v1 → the Redis keys quotes read. Records are keyed by cell, so one cell's updates apply in order. */
@Component
@ConditionalOnProperty(name = "rd.pricing.surge.enabled", havingValue = "true", matchIfMissing = true)
class SurgeListener {

    private static final Logger log = LoggerFactory.getLogger(SurgeListener.class);

    private final SurgeBoard board;
    private final JsonMapper json;

    SurgeListener(SurgeBoard board, JsonMapper json) {
        this.board = board;
        this.json = json;
    }

    @KafkaListener(topics = Topics.SURGE, groupId = "pricing-surge-writer")
    void onSurge(ConsumerRecord<String, String> record) {
        try {
            JsonNode value = json.readTree(record.value());
            board.apply(value.path("city").asString(), value.path("cell").asString(),
                    new BigDecimal(value.path("multiplier").asString()), Instant.parse(value.path("at").asString()));
        } catch (RuntimeException e) {
            log.warn("Skipping malformed surge record at offset {}: {}", record.offset(), e.toString());
        }
    }
}
