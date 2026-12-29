package com.ridedispatch.outbox;

import com.ridedispatch.common.events.EventHeaders;
import com.ridedispatch.common.observability.StoredTraceContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes a service's outbox rows to its topic (key: aggregate id).
 *
 * <ul>
 *   <li><b>One relay at a time:</b> each batch runs under a transaction-scoped PostgreSQL advisory lock, so several
 *       instances of a service never publish concurrently (which could reorder one aggregate's events).</li>
 *   <li><b>Order:</b> rows are published by position; one aggregate's rows are written in commit order because its
 *       writes are serialized (optimistic locking or row locks). The idempotent producer keeps per-partition order
 *       across retries.</li>
 *   <li><b>At-least-once:</b> rows are marked published only after the broker acknowledged every record of the batch,
 *       in the same transaction; a failure rolls back and the batch is retried. Consumers de-duplicate on event id.</li>
 * </ul>
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 200;

    private record Row(long position, UUID eventId, UUID aggregateId, String eventType, String payload,
            @org.jspecify.annotations.Nullable String traceparent) {
    }

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final long lockKey;
    private final StoredTraceContext traces;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Counter published;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong oldestPendingAgeMillis = new AtomicLong();

    /**
     * @param topic   where this service's events go
     * @param lockKey PostgreSQL advisory-lock key, unique per service database (any constant)
     * @param traces  each row is published in a child span of the trace stored with it (the request that wrote it),
     *                so one trace runs from the request through Kafka to every consumer
     */
    public OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, PlatformTransactionManager transactionManager,
            Clock clock, MeterRegistry meters, String topic, long lockKey, StoredTraceContext traces) {
        this.traces = traces;
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.topic = topic;
        this.lockKey = lockKey;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.published = Counter.builder("rd.outbox.published").description("Events published from the outbox").register(meters);
        Gauge.builder("rd.outbox.pending", pending, AtomicLong::get).description("Unpublished outbox rows").register(meters);
        Gauge.builder("rd.outbox.lag", oldestPendingAgeMillis, v -> v.get() / 1000.0).baseUnit("seconds")
                .description("Age of the oldest unpublished outbox row").register(meters);
    }

    /** Publishes until the outbox is drained (or another instance holds the lock). Returns rows published. */
    public int drain() {
        int total = 0;
        int batch;
        do {
            batch = publishBatch();
            total += batch;
        } while (batch == BATCH);
        refreshGauges();
        return total;
    }

    int publishBatch() {
        Integer count = tx.execute(status -> {
            Boolean locked = jdbc.sql("SELECT pg_try_advisory_xact_lock(:key)").param("key", lockKey).query(Boolean.class).single();
            if (!Boolean.TRUE.equals(locked)) {
                return 0;
            }
            List<Row> rows = jdbc.sql("SELECT position, event_id, aggregate_id, event_type, payload::text AS payload, traceparent "
                            + "FROM outbox WHERE published_at IS NULL ORDER BY position LIMIT :limit")
                    .param("limit", BATCH)
                    .query((rs, i) -> new Row(rs.getLong("position"), rs.getObject("event_id", UUID.class),
                            rs.getObject("aggregate_id", UUID.class), rs.getString("event_type"), rs.getString("payload"),
                            rs.getString("traceparent")))
                    .list();
            if (rows.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>(rows.size());
            for (Row row : rows) {
                ProducerRecord<String, String> record = new ProducerRecord<>(topic, row.aggregateId().toString(), row.payload());
                record.headers().add(EventHeaders.EVENT_ID, row.eventId().toString().getBytes(StandardCharsets.UTF_8));
                record.headers().add(EventHeaders.EVENT_TYPE, row.eventType().getBytes(StandardCharsets.UTF_8));
                sends.add(traces.continueAs(row.traceparent(), "outbox publish " + row.eventType(), () -> kafka.send(record)));
            }
            try {
                CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("Kafka did not acknowledge the outbox batch; it will be retried", e);
            }
            Long[] positions = rows.stream().map(Row::position).toArray(Long[]::new);
            jdbc.sql("UPDATE outbox SET published_at = :now WHERE position = ANY(:positions)")
                    .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                    .param("positions", positions)
                    .update();
            return rows.size();
        });
        int n = Objects.requireNonNull(count);
        published.increment(n);
        return n;
    }

    /** Deletes rows published more than {@code retention} ago. */
    public int purge(Duration retention) {
        return jdbc.sql("DELETE FROM outbox WHERE published_at < :cutoff")
                .param("cutoff", OffsetDateTime.ofInstant(clock.instant().minus(retention), ZoneOffset.UTC)).update();
    }

    private void refreshGauges() {
        try {
            pending.set(Objects.requireNonNull(jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single()));
            OffsetDateTime oldest = jdbc.sql("SELECT min(created_at) FROM outbox WHERE published_at IS NULL")
                    .query(OffsetDateTime.class).optional().orElse(null);
            oldestPendingAgeMillis.set(oldest == null ? 0 : Math.max(0, Duration.between(oldest.toInstant(), Instant.now(clock)).toMillis()));
        } catch (RuntimeException e) {
            log.debug("Could not refresh outbox gauges: {}", e.toString());
        }
    }
}
