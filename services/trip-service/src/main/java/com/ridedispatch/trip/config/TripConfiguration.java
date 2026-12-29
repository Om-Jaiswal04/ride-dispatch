package com.ridedispatch.trip.config;

import com.ridedispatch.common.domain.Clocks;
import com.ridedispatch.quote.QuoteCodec;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.outbox.OutboxRelay;
import com.ridedispatch.outbox.OutboxWriter;
import com.ridedispatch.trip.application.OutboxRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import com.ridedispatch.trip.application.RideService;
import com.ridedispatch.trip.application.TripCommandService;
import com.ridedispatch.trip.application.ServiceAreas;
import com.ridedispatch.trip.application.TripPolicy;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({TripPolicy.class, CitiesProperties.class, QuoteSigningProperties.class})
class TripConfiguration {

    @Bean
    ServiceAreas serviceAreas(CitiesProperties properties) {
        return new ConfiguredServiceAreas(properties.toCities());
    }

    /** Advisory-lock key of trip-service's outbox relay ("rideoutb"). */
    static final long OUTBOX_LOCK_KEY = 0x7269_6465_6f75_7462L;

    @Bean
    OutboxWriter outboxWriter(JdbcClient jdbc, JsonMapper json, com.ridedispatch.common.observability.StoredTraceContext traces) {
        return new OutboxWriter(jdbc, json, traces);
    }

    @Bean
    OutboxRepository outboxRepository(OutboxWriter writer) {
        return writer::append;
    }

    @Bean
    OutboxRelay outboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, PlatformTransactionManager tx, Clock clock,
            MeterRegistry meters, com.ridedispatch.common.observability.StoredTraceContext traces) {
        return new OutboxRelay(jdbc, kafka, tx, clock, meters, Topics.TRIP_EVENTS, OUTBOX_LOCK_KEY, traces);
    }

    /** Poison payment events go to payment.events.v1.DLT; anything else (database down) is retried with backoff. */
    @Bean
    org.springframework.kafka.listener.CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        org.springframework.util.backoff.ExponentialBackOff backOff = new org.springframework.util.backoff.ExponentialBackOff(200, 2.0);
        backOff.setMaxInterval(5_000);
        var recoverer = new org.springframework.kafka.listener.DeadLetterPublishingRecoverer(kafka,
                (record, error) -> new org.apache.kafka.common.TopicPartition(Topics.deadLetterOf(record.topic()), record.partition()));
        var handler = new org.springframework.kafka.listener.DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(tools.jackson.core.JacksonException.class, IllegalArgumentException.class,
                NullPointerException.class);
        return handler;
    }

    @Bean
    QuoteCodec quoteCodec(QuoteSigningProperties signing) {
        return new QuoteCodec(signing.quoteKeys());
    }

    @Bean
    Clock clock() {
        return Clocks.microsecondUtc();
    }

    /** Housekeeping. Safe on every instance at once: the purge is an idempotent DELETE. */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = "rd.trips.purge.enabled", havingValue = "true", matchIfMissing = true)
    static class Housekeeping {

        private static final Logger log = LoggerFactory.getLogger(Housekeeping.class);

        private final RideService rides;
        private final OutboxRelay relay;
        private final TripCommandService commands;

        Housekeeping(RideService rides, OutboxRelay relay, TripCommandService commands) {
            this.rides = rides;
            this.relay = relay;
            this.commands = commands;
        }

        @Scheduled(fixedDelayString = "${rd.trips.purge.interval:PT1H}", initialDelayString = "PT1M")
        void purgeIdempotencyKeys() {
            int deleted = rides.purgeExpiredIdempotencyKeys();
            if (deleted > 0) {
                log.info("Purged {} expired idempotency keys", deleted);
            }
        }

        @Scheduled(fixedDelayString = "${rd.trips.purge.interval:PT1H}", initialDelayString = "PT2M")
        void purgePublishedOutbox() {
            int deleted = relay.purge(java.time.Duration.ofDays(7));
            if (deleted > 0) {
                log.info("Purged {} published outbox rows", deleted);
            }
        }

        /** Safety net: trips stuck in SEARCHING longer than rd.trips.policy.max-search-time. */
        @Scheduled(fixedDelayString = "${rd.trips.reconcile.interval:PT30S}", initialDelayString = "PT30S")
        void reconcileStuckSearches() {
            commands.closeStuckSearches();
        }
    }

    /** Publishes the outbox continuously; one instance at a time (advisory lock inside the relay). */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = "rd.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
    static class OutboxPublishing {

        private static final Logger log = LoggerFactory.getLogger(OutboxPublishing.class);

        private final OutboxRelay relay;

        OutboxPublishing(OutboxRelay relay) {
            this.relay = relay;
        }

        @Scheduled(fixedDelayString = "${rd.outbox.relay.interval:100ms}")
        void publish() {
            try {
                relay.drain();
            } catch (RuntimeException e) {
                log.warn("Outbox relay failed, retrying: {}", e.getMessage());
            }
        }
    }
}
