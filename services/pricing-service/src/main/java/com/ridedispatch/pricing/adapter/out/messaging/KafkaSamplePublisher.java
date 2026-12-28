package com.ridedispatch.pricing.adapter.out.messaging;

import com.ridedispatch.common.events.Topics;
import com.ridedispatch.pricing.application.SupplySampler;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Supply samples to the surge topology (key: city). Fire-and-forget: the next sample replaces a lost one. */
@Component
class KafkaSamplePublisher implements SupplySampler.SamplePublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaSamplePublisher.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;

    KafkaSamplePublisher(KafkaTemplate<String, String> kafka, JsonMapper json) {
        this.kafka = kafka;
        this.json = json;
    }

    @Override
    public void publish(SupplySampler.Sample sample) {
        String value = json.writeValueAsString(Map.of("at", sample.atMillis(), "cells", sample.cells()));
        kafka.send(Topics.SURGE_SUPPLY, sample.cityId(), value).whenComplete((result, error) -> {
            if (error != null) {
                log.warn("Supply sample for {} not published: {}", sample.cityId(), error.toString());
            }
        });
    }
}
