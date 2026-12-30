package com.ridedispatch.common.observability.kafka;

import com.ridedispatch.common.events.Topics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

/**
 * The services' Kafka error policy, in one place:
 * <ul>
 *   <li>a record that cannot be understood (malformed JSON, invalid values) goes to {@code <topic>.DLT} at once, on the
 *       same partition, and is counted in {@code rd.kafka.dead.letters{topic}} — an alert fires on any increase;</li>
 *   <li>anything else (database or downstream unavailable) is retried with capped exponential backoff, indefinitely:
 *       dropping a valid domain event would lose a trip or a payment.</li>
 * </ul>
 */
public final class DeadLetters {

    public static final String METRIC = "rd.kafka.dead.letters";

    private DeadLetters() {
    }

    public static CommonErrorHandler errorHandler(KafkaTemplate<String, String> kafka, MeterRegistry meters) {
        ExponentialBackOff backOff = new ExponentialBackOff(200, 2.0);
        backOff.setMaxInterval(5_000);
        DeadLetterPublishingRecoverer publisher = new DeadLetterPublishingRecoverer(kafka,
                (record, error) -> new TopicPartition(Topics.deadLetterOf(record.topic()), record.partition()));
        ConsumerRecordRecoverer counting = (record, error) -> {
            publisher.accept(record, error);
            counter(meters, record.topic()).increment();
        };
        DefaultErrorHandler handler = new DefaultErrorHandler(counting, backOff);
        handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class, NullPointerException.class);
        return handler;
    }

    /** For consumers that dead-letter by hand (batch listeners). */
    public static Counter counter(MeterRegistry meters, String sourceTopic) {
        return Counter.builder(METRIC).tag("topic", sourceTopic)
                .description("Records sent to the dead-letter topic (they need a human)").register(meters);
    }
}
