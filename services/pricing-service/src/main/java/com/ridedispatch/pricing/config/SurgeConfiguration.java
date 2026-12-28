package com.ridedispatch.pricing.config;

import com.ridedispatch.pricing.adapter.in.streams.SurgeTopology;
import com.ridedispatch.pricing.application.Cells;
import com.ridedispatch.pricing.application.PricingProperties;
import com.ridedispatch.pricing.application.SupplySampler;
import com.ridedispatch.pricing.application.SurgeSettings;
import org.apache.kafka.streams.StreamsBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** The surge pipeline: supply sampling, the Kafka Streams topology. Off with {@code rd.pricing.surge.enabled=false}. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "rd.pricing.surge.enabled", havingValue = "true", matchIfMissing = true)
@EnableKafkaStreams
@EnableScheduling
class SurgeConfiguration {

    /** Marker bean: the topology is defined on Spring's StreamsBuilder, which starts and stops it with the context. */
    record SurgeTopologyDefined() {
    }

    @Bean
    SurgeTopologyDefined surgeTopology(StreamsBuilder builder, SurgeSettings settings, PricingProperties pricing, Cells cells) {
        SurgeTopology.define(builder, settings, settings.model(pricing.maxSurge()), cells);
        return new SurgeTopologyDefined();
    }

    @Bean
    SupplySchedule supplySchedule(SupplySampler sampler) {
        return new SupplySchedule(sampler);
    }

    static final class SupplySchedule {

        private final SupplySampler sampler;

        SupplySchedule(SupplySampler sampler) {
            this.sampler = sampler;
        }

        @Scheduled(fixedDelayString = "${rd.pricing.surge.sample-interval:15s}")
        void sample() {
            sampler.sample();
        }
    }
}
