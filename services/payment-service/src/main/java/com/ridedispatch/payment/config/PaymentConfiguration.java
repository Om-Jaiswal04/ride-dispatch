package com.ridedispatch.payment.config;

import com.ridedispatch.common.domain.Clocks;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.outbox.OutboxRelay;
import com.ridedispatch.outbox.OutboxWriter;
import com.ridedispatch.payment.adapter.out.psp.HttpPspClient;
import com.ridedispatch.payment.application.PaymentEventPublisher;
import com.ridedispatch.payment.application.PaymentIntents;
import com.ridedispatch.payment.application.PaymentProcessor;
import com.ridedispatch.payment.application.PaymentQueries;
import com.ridedispatch.payment.application.PaymentRepository;
import com.ridedispatch.payment.application.PaymentSettings;
import com.ridedispatch.payment.application.PspClient;
import com.ridedispatch.payment.application.Transactions;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Objects;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentSettings.class)
class PaymentConfiguration {

    /** Advisory-lock key of payment-service's outbox relay ("payoutbx"). */
    static final long OUTBOX_LOCK_KEY = 0x7061_796f_7574_6278L;

    @Bean
    Clock clock() {
        return Clocks.microsecondUtc();
    }

    @Bean
    Transactions transactions(PlatformTransactionManager manager) {
        TransactionTemplate template = new TransactionTemplate(manager);
        return new Transactions() {
            @Override
            public <T> T inTransaction(java.util.function.Supplier<T> work) {
                return template.execute(status -> work.get());
            }
        };
    }

    @Bean
    PspClient pspClient(PaymentSettings settings, MeterRegistry meters, io.micrometer.observation.ObservationRegistry observations) {
        PaymentSettings.Psp psp = settings.psp();
        return new HttpPspClient(psp.baseUrl(), psp.apiKey(), psp.connectTimeout(), psp.timeout(), meters, observations);
    }

    @Bean
    OutboxWriter outboxWriter(JdbcClient jdbc, JsonMapper json, com.ridedispatch.common.observability.StoredTraceContext traces) {
        return new OutboxWriter(jdbc, json, traces);
    }

    @Bean
    OutboxRelay outboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, PlatformTransactionManager tx, Clock clock,
            MeterRegistry meters, com.ridedispatch.common.observability.StoredTraceContext traces) {
        return new OutboxRelay(jdbc, kafka, tx, clock, meters, Topics.PAYMENT_EVENTS, OUTBOX_LOCK_KEY, traces);
    }

    @Bean
    PaymentIntents paymentIntents(PaymentRepository payments, PaymentEventPublisher events, Transactions tx, Clock clock) {
        return new PaymentIntents(payments, events, tx, clock);
    }

    @Bean
    PaymentQueries paymentQueries(PaymentRepository payments, Transactions tx) {
        return new PaymentQueries(payments, tx);
    }

    @Bean
    PaymentProcessor paymentProcessor(PaymentRepository payments, PspClient psp, PaymentEventPublisher events, Transactions tx,
            Clock clock, PaymentSettings settings) {
        PaymentSettings.Worker w = settings.worker();
        return new PaymentProcessor(payments, psp, events, tx, clock, w.lease(), w.batch(), w.maxConcurrentCalls());
    }

    /** Poison records go to trip.events.v1.DLT; anything else (database down) is retried with backoff. */
    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka, io.micrometer.core.instrument.MeterRegistry meters) {
        return com.ridedispatch.common.observability.kafka.DeadLetters.errorHandler(kafka, meters);
    }

    /**
     * {@code payments.unsettled}: payments whose next step is more than 60 s overdue — the worker is not keeping up,
     * or the provider has been unavailable/unknown for long. Refreshed every 15 s by one indexed count.
     */
    @Bean
    java.util.concurrent.atomic.AtomicLong unsettledPayments(MeterRegistry meters) {
        java.util.concurrent.atomic.AtomicLong unsettled = new java.util.concurrent.atomic.AtomicLong();
        io.micrometer.core.instrument.Gauge.builder("payments.unsettled", unsettled, java.util.concurrent.atomic.AtomicLong::get)
                .description("Payments whose next step is more than 60 s overdue").register(meters);
        return unsettled;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Schedules {

        private static final Logger log = LoggerFactory.getLogger(Schedules.class);

        private final OutboxRelay relay;
        private final PaymentRepository payments;
        private final Transactions tx;
        private final Clock clock;
        private final java.util.concurrent.atomic.AtomicLong unsettled;

        Schedules(OutboxRelay relay, PaymentRepository payments, Transactions tx, Clock clock,
                java.util.concurrent.atomic.AtomicLong unsettledPayments) {
            this.relay = relay;
            this.payments = payments;
            this.tx = tx;
            this.clock = clock;
            this.unsettled = unsettledPayments;
        }

        @Scheduled(fixedDelayString = "PT15S", initialDelayString = "PT15S")
        void refreshUnsettled() {
            try {
                unsettled.set(tx.inTransaction(() -> payments.countOverdue(clock.instant().minusSeconds(60))));
            } catch (RuntimeException e) {
                log.debug("Could not refresh payments.unsettled: {}", e.toString());
            }
        }

        @Scheduled(fixedDelayString = "${rd.outbox.relay.interval:100ms}")
        void publish() {
            try {
                relay.drain();
            } catch (RuntimeException e) {
                log.warn("Outbox relay failed, retrying: {}", e.getMessage());
            }
        }

        @Scheduled(fixedDelayString = "PT1H")
        void purge() {
            relay.purge(java.time.Duration.ofDays(7));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = "rd.payments.worker.enabled", havingValue = "true", matchIfMissing = true)
    static class Worker {

        private static final Logger log = LoggerFactory.getLogger(Worker.class);

        private final PaymentProcessor processor;

        Worker(PaymentProcessor processor) {
            this.processor = Objects.requireNonNull(processor);
        }

        /** Drains everything due, then waits {@code interval}. */
        @Scheduled(fixedDelayString = "${rd.payments.worker.interval:200ms}")
        void work() {
            try {
                while (processor.runOnce() > 0) {
                    // keep going while there is due work
                }
            } catch (RuntimeException e) {
                log.warn("Payment worker round failed, retrying: {}", e.toString());
            }
        }
    }
}
