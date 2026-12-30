package com.ridedispatch.payment.adapter.out.persistence;

import com.ridedispatch.payment.application.PaymentRepository;
import com.ridedispatch.payment.domain.Intent;
import com.ridedispatch.payment.domain.Payment;
import com.ridedispatch.payment.domain.PaymentStatus;
import com.ridedispatch.payment.domain.PspOperation;
import com.ridedispatch.payment.domain.PspResponse;
import com.ridedispatch.payment.domain.Step;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain SQL (ADR-0013), optimistic version checks, and SKIP LOCKED claiming so workers never block each other. */
@Repository
class JdbcPaymentRepository implements PaymentRepository {

    static final class ConcurrentPaymentModificationException extends RuntimeException {
        ConcurrentPaymentModificationException(UUID tripId) {
            super("payment " + tripId + " was modified concurrently");
        }
    }

    private static final String COLUMNS = """
            trip_id, rider_id, currency, estimate, auth_amount, status, psp_authorization_id, intent, intent_amount,
            captured_amount, shortfall, pending_op, outcome_unknown, attempts, next_attempt_at, lease_owner, lease_until,
            failure_reason, version, created_at, updated_at""";

    private final JdbcClient jdbc;

    JdbcPaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Payment> findForUpdate(UUID tripId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE trip_id = :id FOR UPDATE").param("id", tripId)
                .query(JdbcPaymentRepository::map).optional();
    }

    @Override
    public Optional<Payment> find(UUID tripId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payments WHERE trip_id = :id").param("id", tripId)
                .query(JdbcPaymentRepository::map).optional();
    }

    @Override
    public boolean insert(Payment payment) {
        return jdbc.sql("INSERT INTO payments (" + COLUMNS + ") VALUES (:tripId, :riderId, :currency, :estimate, :authAmount, "
                        + ":status, :authorizationId, :intent, :intentAmount, :capturedAmount, :shortfall, :pendingOp, "
                        + ":outcomeUnknown, :attempts, :nextAttemptAt, :leaseOwner, :leaseUntil, :failureReason, 0, :createdAt, "
                        + ":updatedAt) ON CONFLICT (trip_id) DO NOTHING")
                .paramSource(params(payment.snapshot()))
                .update() == 1;
    }

    @Override
    public void update(Payment payment) {
        Payment.Snapshot s = payment.snapshot();
        int updated = jdbc.sql("""
                        UPDATE payments SET status = :status, psp_authorization_id = :authorizationId, intent = :intent,
                               intent_amount = :intentAmount, captured_amount = :capturedAmount, shortfall = :shortfall,
                               pending_op = :pendingOp, outcome_unknown = :outcomeUnknown, attempts = :attempts,
                               next_attempt_at = :nextAttemptAt, lease_owner = :leaseOwner, lease_until = :leaseUntil,
                               failure_reason = :failureReason, updated_at = :updatedAt, version = version + 1
                         WHERE trip_id = :tripId AND version = :version""")
                .paramSource(params(s).addValue("version", s.version()))
                .update();
        if (updated == 0) {
            throw new ConcurrentPaymentModificationException(s.tripId());
        }
    }

    @Override
    public List<Payment> claimDue(Instant now, UUID owner, Duration lease, int limit) {
        return jdbc.sql("""
                        WITH due AS (
                            SELECT trip_id FROM payments
                             WHERE next_attempt_at <= :now AND (lease_until IS NULL OR lease_until < :now)
                             ORDER BY next_attempt_at
                             LIMIT :limit
                             FOR UPDATE SKIP LOCKED)
                        UPDATE payments p SET lease_owner = :owner, lease_until = :until, version = p.version + 1
                          FROM due WHERE p.trip_id = due.trip_id
                        RETURNING""" + " " + prefixed())
                .param("now", utc(now)).param("limit", limit).param("owner", owner).param("until", utc(now.plus(lease)))
                .query(JdbcPaymentRepository::map).list();
    }

    @Override
    public long countOverdue(Instant cutoff) {
        return jdbc.sql("SELECT count(*) FROM payments WHERE next_attempt_at < :cutoff").param("cutoff", utc(cutoff))
                .query(Long.class).single();
    }

    @Override
    public void recordAttempt(UUID tripId, Step step, PspResponse response, Instant at) {
        String detail = switch (response) {
            case PspResponse.Succeeded s -> s.authorizationId() != null ? s.authorizationId() : String.valueOf(s.amount());
            case PspResponse.Declined d -> d.code();
            case PspResponse.Rejected r -> r.code();
            case PspResponse.NotExecuted n -> n.detail();
            case PspResponse.Unknown u -> u.detail();
            case PspResponse.NeverSeen n -> "never seen by the provider";
        };
        jdbc.sql("INSERT INTO payment_attempts (trip_id, operation, kind, outcome, detail, attempted_at) "
                        + "VALUES (:tripId, :op, :kind, :outcome, :detail, :at)")
                .param("tripId", tripId)
                .param("op", step.operation() == null ? "NONE" : step.operation().name())
                .param("kind", step.kind().name())
                .param("outcome", response.getClass().getSimpleName().toUpperCase(java.util.Locale.ROOT))
                .param("detail", detail.length() > 200 ? detail.substring(0, 200) : detail)
                .param("at", utc(at))
                .update();
    }

    @Override
    public boolean markProcessed(UUID eventId, Instant at) {
        return jdbc.sql("INSERT INTO processed_events (event_id, processed_at) VALUES (:id, :at) ON CONFLICT DO NOTHING")
                .param("id", eventId).param("at", utc(at)).update() == 1;
    }

    /** Deletes inbox entries older than the retention of the topics they came from (redeliveries cannot be older). */
    int purgeProcessedEvents(Instant before) {
        return jdbc.sql("DELETE FROM processed_events WHERE processed_at < :before").param("before", utc(before)).update();
    }

    private static String prefixed() {
        StringBuilder out = new StringBuilder();
        for (String column : COLUMNS.split(",")) {
            out.append(out.isEmpty() ? "" : ", ").append("p.").append(column.strip());
        }
        return out.toString();
    }

    private static MapSqlParameterSource params(Payment.Snapshot s) {
        return new MapSqlParameterSource()
                .addValue("tripId", s.tripId())
                .addValue("riderId", s.riderId())
                .addValue("currency", s.currency().getCurrencyCode())
                .addValue("estimate", s.estimate())
                .addValue("authAmount", s.authAmount())
                .addValue("status", s.status().name())
                .addValue("authorizationId", s.authorizationId())
                .addValue("intent", s.intent().name())
                .addValue("intentAmount", s.intentAmount())
                .addValue("capturedAmount", s.capturedAmount())
                .addValue("shortfall", s.shortfall())
                .addValue("pendingOp", s.pendingOp() == null ? null : s.pendingOp().name())
                .addValue("outcomeUnknown", s.outcomeUnknown())
                .addValue("attempts", s.attempts())
                .addValue("nextAttemptAt", utcOrNull(s.nextAttemptAt()))
                .addValue("leaseOwner", s.leaseOwner())
                .addValue("leaseUntil", utcOrNull(s.leaseUntil()))
                .addValue("failureReason", s.failureReason())
                .addValue("createdAt", utc(s.createdAt()))
                .addValue("updatedAt", utc(s.updatedAt()));
    }

    private static Payment map(ResultSet rs, int row) throws SQLException {
        String pendingOp = rs.getString("pending_op");
        return Payment.restore(new Payment.Snapshot(
                rs.getObject("trip_id", UUID.class),
                rs.getObject("rider_id", UUID.class),
                Currency.getInstance(rs.getString("currency")),
                rs.getBigDecimal("estimate"),
                rs.getBigDecimal("auth_amount"),
                instant(rs, "created_at"),
                rs.getLong("version"),
                PaymentStatus.valueOf(rs.getString("status")),
                rs.getString("psp_authorization_id"),
                Intent.valueOf(rs.getString("intent")),
                rs.getBigDecimal("intent_amount"),
                rs.getBigDecimal("captured_amount"),
                rs.getBigDecimal("shortfall"),
                pendingOp == null ? null : PspOperation.valueOf(pendingOp),
                rs.getBoolean("outcome_unknown"),
                rs.getInt("attempts"),
                instantOrNull(rs, "next_attempt_at"),
                rs.getObject("lease_owner", UUID.class),
                instantOrNull(rs, "lease_until"),
                rs.getString("failure_reason"),
                instant(rs, "updated_at")));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static @Nullable Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static @Nullable OffsetDateTime utcOrNull(@Nullable Instant instant) {
        return instant == null ? null : utc(instant);
    }
}
