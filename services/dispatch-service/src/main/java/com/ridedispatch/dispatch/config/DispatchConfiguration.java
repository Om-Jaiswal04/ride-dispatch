package com.ridedispatch.dispatch.config;

import com.ridedispatch.common.domain.Clocks;
import com.ridedispatch.common.events.Topics;
import com.ridedispatch.dispatch.adapter.out.http.ServiceTokenProvider;
import com.ridedispatch.dispatch.adapter.out.http.TripServiceClient;
import com.ridedispatch.dispatch.application.DispatchProperties;
import com.ridedispatch.dispatch.application.TripCommands;
import com.ridedispatch.driverstate.DriverStateRedis;
import java.net.URI;
import org.apache.kafka.common.TopicPartition;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({DispatchProperties.class, DispatchConfiguration.Downstream.class})
class DispatchConfiguration {

    /**
     * {@code rd.downstream.*}: where trip-service and the token endpoint live, and dispatch's client credentials.
     */
    @ConfigurationProperties("rd.downstream")
    record Downstream(URI tripServiceUrl, URI tokenUrl, String clientId, String clientSecret, Duration timeout) {
    }

    @Bean
    Clock clock() {
        return Clocks.microsecondUtc();
    }

    @Bean
    DriverStateRedis driverStateRedis(StringRedisTemplate redis) {
        return new DriverStateRedis(redis);
    }

    /** Instrumented: client spans, and the trace context travels in a W3C traceparent header. */
    @Bean
    HttpClient downstreamHttpClient(io.micrometer.core.instrument.MeterRegistry meters,
            io.micrometer.observation.ObservationRegistry observations) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        return io.micrometer.java11.instrument.binder.jdk.MicrometerHttpClient.instrumentationBuilder(client, meters)
                .observationRegistry(observations).build();
    }

    @Bean
    ServiceTokenProvider serviceTokenProvider(HttpClient http, Downstream downstream, JsonMapper json, Clock clock) {
        return new ServiceTokenProvider(http, downstream.tokenUrl(), downstream.clientId(), downstream.clientSecret(), json, clock);
    }

    @Bean
    TripCommands tripCommands(HttpClient http, Downstream downstream, ServiceTokenProvider tokens, JsonMapper json,
            io.micrometer.core.instrument.MeterRegistry meters) {
        io.github.resilience4j.circuitbreaker.CircuitBreaker breaker = io.github.resilience4j.circuitbreaker.CircuitBreaker.of(
                "trip-service", TripServiceClient.defaultBreakerConfig());
        // 0 closed, 1 open, 2 half-open (alert on > 0); transitions are logged.
        io.micrometer.core.instrument.Gauge.builder("dispatch.trip.breaker.state", breaker, b -> switch (b.getState()) {
                    case CLOSED -> 0;
                    case OPEN, FORCED_OPEN -> 1;
                    default -> 2;
                }).description("Circuit breaker on dispatch -> trip-service").register(meters);
        io.micrometer.core.instrument.Counter rejected = io.micrometer.core.instrument.Counter.builder("dispatch.trip.breaker.rejected")
                .description("Calls not made because the breaker was open").register(meters);
        breaker.getEventPublisher()
                .onCallNotPermitted(e -> rejected.increment())
                .onStateTransition(e -> org.slf4j.LoggerFactory.getLogger(TripServiceClient.class)
                        .warn("Circuit breaker to trip-service: {}", e.getStateTransition()));
        return new TripServiceClient(http, downstream.tripServiceUrl(), tokens, json, downstream.timeout(), breaker);
    }

    /**
     * Malformed events (cannot be parsed) go to the dead-letter topic at once. Anything else — Redis or trip-service
     * unavailable — is retried with capped backoff indefinitely: dropping a valid trip event would lose a trip.
     *
     * <p>The destination is set explicitly: Spring Kafka's default is {@code <topic>-dlt}, but our topics (created
     * explicitly; broker auto-creation is off) are {@code <topic>.DLT}. With the default, publishing the dead letter
     * would fail and the poison event would be retried forever, blocking its partition.
     */
    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        ExponentialBackOff backOff = new ExponentialBackOff(200, 2.0);
        backOff.setMaxInterval(5_000);
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, error) -> new TopicPartition(Topics.deadLetterOf(record.topic()), record.partition()));
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class, NullPointerException.class);
        return handler;
    }
}
