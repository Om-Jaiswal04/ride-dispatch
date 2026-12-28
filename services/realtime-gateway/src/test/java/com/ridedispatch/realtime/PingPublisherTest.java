package com.ridedispatch.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import org.mockito.ArgumentMatchers;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ridedispatch.common.events.DriverLocationPing;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.json.JsonMapper;

/** A Kafka outage must degrade to dropped, counted pings — never to errors that kill driver connections. */
class PingPublisherTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final RealtimeMetrics metrics = new RealtimeMetrics(meters);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final PingPublisher publisher = new PingPublisher(kafka, JsonMapper.builder().build(), metrics);
    private final DriverLocationPing ping = new DriverLocationPing(1, UUID.randomUUID(), 12.9, 77.6, null, null, null, Instant.now());

    @Test
    void producerThatCannotAcceptRecordsDropsThePing() {
        when(kafka.send(ArgumentMatchers.<ProducerRecord<String, String>>any())).thenThrow(new TimeoutException("metadata unavailable after 1000 ms"));
        publisher.publish(ping).block();
        assertThat(metrics.dropped.count()).isEqualTo(1);
        assertThat(metrics.published.count()).isZero();
    }

    @Test
    void failedDeliveryIsCountedAsDropped() {
        when(kafka.send(ArgumentMatchers.<ProducerRecord<String, String>>any())).thenReturn(CompletableFuture.failedFuture(new TimeoutException("delivery timeout")));
        publisher.publish(ping).block();
        assertThat(metrics.dropped.count()).isEqualTo(1);
    }

    @Test
    void successfulDeliveryIsCounted() {
        CompletableFuture<SendResult<String, String>> ok = CompletableFuture.completedFuture(null);
        when(kafka.send(ArgumentMatchers.<ProducerRecord<String, String>>any())).thenReturn(ok);
        publisher.publish(ping).block();
        assertThat(metrics.published.count()).isEqualTo(1);
    }
}
