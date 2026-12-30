package com.ridedispatch.trip.adapter.out.persistence;

import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.trip.application.ActiveTripConflictException;
import com.ridedispatch.trip.application.ConcurrentTripModificationException;
import com.ridedispatch.trip.application.QuoteAlreadyUsedException;
import com.ridedispatch.trip.application.TripRepository;
import com.ridedispatch.trip.domain.Actor;
import com.ridedispatch.trip.domain.Trip;
import com.ridedispatch.trip.domain.TripStatus;
import com.ridedispatch.trip.domain.TripTransition;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain SQL for the trip aggregate (ADR-0013): explicit optimistic locking ({@code WHERE version = ?}) and no ORM
 * session state between the domain and the database.
 */
@Repository
class JdbcTripRepository implements TripRepository {

    private static final String COLUMNS = """
            id, rider_id, driver_id, city_id, vehicle_type, status, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng,
            currency, estimated_fare, surge_multiplier, final_fare, requested_at, assigned_at, arrived_at, started_at,
            completed_at, cancelled_at, cancelled_by, cancel_reason, version, start_code, start_code_failures,
            cancellation_fee, end_lat, end_lng, quote_id, pickup_h3, fare_base, fare_per_km, fare_minimum, road_factor""";

    /** Read-only for the aggregate: written by {@link #recordPaymentStatus} only. */
    private static final String SELECT_COLUMNS = COLUMNS + ", payment_status";

    private static final String ACTIVE = "('SEARCHING', 'DRIVER_ASSIGNED', 'DRIVER_ARRIVED', 'IN_PROGRESS')";

    private final JdbcClient jdbc;

    JdbcTripRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(Trip trip) {
        Trip.Snapshot s = trip.snapshot();
        try {
            jdbc.sql("INSERT INTO trips (" + COLUMNS + ", updated_at) VALUES (:id, :riderId, :driverId, :cityId, "
                            + ":vehicleType, :status, :pickupLat, :pickupLng, :dropoffLat, :dropoffLng, :currency, "
                            + ":estimatedFare, :surge, :finalFare, :requestedAt, :assignedAt, :arrivedAt, :startedAt, "
                            + ":completedAt, :cancelledAt, :cancelledBy, :cancelReason, 0, :startCode, :startCodeFailures, "
                            + ":cancellationFee, :endLat, :endLng, :quoteId, :pickupCell, :fareBase, :farePerKm, :fareMinimum, "
                            + ":roadFactor, :updatedAt)")
                    .paramSource(params(s).addValue("updatedAt", utc(s.requestedAt())))
                    .update();
        } catch (DuplicateKeyException e) {
            throw translate(e);
        }
        appendTransitions(trip);
    }

    @Override
    public void update(Trip trip) {
        Trip.Snapshot s = trip.snapshot();
        List<TripTransition> transitions = trip.pendingTransitions();
        int updated;
        try {
            updated = jdbc.sql("""
                            UPDATE trips SET status = :status, driver_id = :driverId, final_fare = :finalFare,
                                   assigned_at = :assignedAt, arrived_at = :arrivedAt, started_at = :startedAt,
                                   completed_at = :completedAt, cancelled_at = :cancelledAt, cancelled_by = :cancelledBy,
                                   cancel_reason = :cancelReason, start_code = :startCode,
                                   start_code_failures = :startCodeFailures, cancellation_fee = :cancellationFee,
                                   end_lat = :endLat, end_lng = :endLng,
                                   version = version + 1, updated_at = COALESCE(:updatedAt, now())
                             WHERE id = :id AND version = :version""")
                    .paramSource(params(s)
                            .addValue("version", s.version())
                            // State can change without a transition (a wrong start code is counted): still versioned.
                            .addValue("updatedAt", transitions.isEmpty() ? null : utc(transitions.getLast().occurredAt())))
                    .update();
        } catch (DuplicateKeyException e) {
            throw translate(e);
        }
        if (updated == 0) {
            throw new ConcurrentTripModificationException(s.id(), s.version());
        }
        appendTransitions(trip);
    }

    @Override
    public Optional<Trip> findById(UUID id) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM trips WHERE id = :id").param("id", id)
                .query(JdbcTripRepository::map).optional();
    }

    @Override
    public Optional<Trip> findActiveByRider(UUID riderId) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM trips WHERE rider_id = :riderId AND status IN " + ACTIVE)
                .param("riderId", riderId).query(JdbcTripRepository::map).optional();
    }

    @Override
    public List<Trip> findSearchingRequestedBefore(Instant cutoff, int limit) {
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM trips WHERE status = 'SEARCHING' AND requested_at < :cutoff "
                        + "ORDER BY requested_at LIMIT :limit")
                .param("cutoff", utc(cutoff)).param("limit", limit).query(JdbcTripRepository::map).list();
    }

    @Override
    public long countSearchingRequestedBefore(Instant cutoff) {
        return jdbc.sql("SELECT count(*) FROM trips WHERE status = 'SEARCHING' AND requested_at < :cutoff")
                .param("cutoff", utc(cutoff)).query(Long.class).single();
    }

    @Override
    public List<Trip> findByRider(UUID riderId, @Nullable UUID before, int limit) {
        // UUIDv7 ids sort by creation time and PostgreSQL compares UUIDs bytewise, so "id < cursor ORDER BY id DESC"
        // is a stable, index-only keyset pagination (no OFFSET, no duplicate/missing rows under concurrent inserts).
        if (before == null) {
            return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM trips WHERE rider_id = :riderId ORDER BY id DESC LIMIT :limit")
                    .param("riderId", riderId).param("limit", limit).query(JdbcTripRepository::map).list();
        }
        return jdbc.sql("SELECT " + SELECT_COLUMNS + " FROM trips WHERE rider_id = :riderId AND id < :before ORDER BY id DESC LIMIT :limit")
                .param("riderId", riderId).param("before", before).param("limit", limit)
                .query(JdbcTripRepository::map).list();
    }

    @Override
    public boolean recordPaymentStatus(UUID tripId, String status) {
        // Forward only: AUTHORIZED (1) < a final status (2); a redelivered older event never regresses it.
        return jdbc.sql("""
                        UPDATE trips SET payment_status = :status
                         WHERE id = :id
                           AND (payment_status IS NULL OR (payment_status = 'AUTHORIZED' AND :status <> 'AUTHORIZED'))""")
                .param("status", status).param("id", tripId).update() == 1;
    }

    private void appendTransitions(Trip trip) {
        for (TripTransition t : trip.pendingTransitions()) {
            jdbc.sql("""
                            INSERT INTO trip_transitions (trip_id, from_status, to_status, actor, actor_id, reason, occurred_at)
                            VALUES (:tripId, :from, :to, :actor, :actorId, :reason, :at)""")
                    .param("tripId", trip.id())
                    .param("from", t.from() == null ? null : t.from().name())
                    .param("to", t.to().name())
                    .param("actor", t.actor().name())
                    .param("actorId", t.actorId())
                    .param("reason", t.reason())
                    .param("at", utc(t.occurredAt()))
                    .update();
        }
    }

    private static RuntimeException translate(DuplicateKeyException e) {
        String constraint = PostgresErrors.constraintName(e);
        if ("ux_trips_active_rider".equals(constraint)) {
            return new ActiveTripConflictException(ActiveTripConflictException.Party.RIDER, e);
        }
        if ("ux_trips_quote".equals(constraint)) {
            return new QuoteAlreadyUsedException(e);
        }
        if ("ux_trips_active_driver".equals(constraint)) {
            return new ActiveTripConflictException(ActiveTripConflictException.Party.DRIVER, e);
        }
        return e;
    }

    /** All parameters in one source: JdbcClient#paramSource replaces, rather than merges with, individual params. */
    private static MapSqlParameterSource params(Trip.Snapshot s) {
        return new MapSqlParameterSource()
                .addValue("id", s.id())
                .addValue("riderId", s.riderId())
                .addValue("driverId", s.driverId())
                .addValue("cityId", s.cityId())
                .addValue("vehicleType", s.vehicleType().name())
                .addValue("status", s.status().name())
                .addValue("pickupLat", s.pickup().lat())
                .addValue("pickupLng", s.pickup().lng())
                .addValue("dropoffLat", s.dropoff().lat())
                .addValue("dropoffLng", s.dropoff().lng())
                .addValue("currency", s.estimatedFare().currency().getCurrencyCode())
                .addValue("estimatedFare", s.estimatedFare().amount())
                .addValue("surge", s.surgeMultiplier())
                .addValue("finalFare", s.finalFare() == null ? null : s.finalFare().amount())
                .addValue("requestedAt", utc(s.requestedAt()))
                .addValue("assignedAt", utcOrNull(s.assignedAt()))
                .addValue("arrivedAt", utcOrNull(s.arrivedAt()))
                .addValue("startedAt", utcOrNull(s.startedAt()))
                .addValue("completedAt", utcOrNull(s.completedAt()))
                .addValue("cancelledAt", utcOrNull(s.cancelledAt()))
                .addValue("cancelledBy", s.cancelledBy() == null ? null : s.cancelledBy().name())
                .addValue("cancelReason", s.cancelReason())
                .addValue("startCode", s.startCode())
                .addValue("startCodeFailures", s.startCodeFailures())
                .addValue("cancellationFee", s.cancellationFee() == null ? null : s.cancellationFee().amount())
                .addValue("endLat", s.endLocation() == null ? null : s.endLocation().lat())
                .addValue("endLng", s.endLocation() == null ? null : s.endLocation().lng())
                .addValue("quoteId", s.quoteId())
                .addValue("pickupCell", s.pickupCell())
                .addValue("fareBase", s.fareCard().base().amount())
                .addValue("farePerKm", s.fareCard().perKm().amount())
                .addValue("fareMinimum", s.fareCard().minimum().amount())
                .addValue("roadFactor", s.fareCard().roadFactor());
    }

    private static Trip map(ResultSet rs, int row) throws SQLException {
        Currency currency = Currency.getInstance(rs.getString("currency"));
        BigDecimal finalFare = rs.getBigDecimal("final_fare");
        String cancelledBy = rs.getString("cancelled_by");
        BigDecimal fee = rs.getBigDecimal("cancellation_fee");
        Double endLat = rs.getObject("end_lat", Double.class);
        Double endLng = rs.getObject("end_lng", Double.class);
        return Trip.restore(new Trip.Snapshot(
                rs.getObject("id", UUID.class),
                rs.getObject("rider_id", UUID.class),
                rs.getString("city_id"),
                VehicleType.valueOf(rs.getString("vehicle_type")),
                GeoPoint.of(rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng")),
                GeoPoint.of(rs.getDouble("dropoff_lat"), rs.getDouble("dropoff_lng")),
                Money.of(rs.getBigDecimal("estimated_fare"), currency),
                rs.getBigDecimal("surge_multiplier"),
                instant(rs, "requested_at"),
                rs.getLong("version"),
                TripStatus.valueOf(rs.getString("status")),
                rs.getObject("driver_id", UUID.class),
                finalFare == null ? null : Money.of(finalFare, currency),
                instantOrNull(rs, "assigned_at"),
                instantOrNull(rs, "arrived_at"),
                instantOrNull(rs, "started_at"),
                instantOrNull(rs, "completed_at"),
                instantOrNull(rs, "cancelled_at"),
                cancelledBy == null ? null : Actor.valueOf(cancelledBy),
                rs.getString("cancel_reason"),
                rs.getString("start_code"),
                rs.getInt("start_code_failures"),
                fee == null ? null : Money.of(fee, currency),
                endLat == null || endLng == null ? null : GeoPoint.of(endLat, endLng),
                rs.getObject("quote_id", UUID.class),
                rs.getString("pickup_h3"),
                new FareCard(Money.of(rs.getBigDecimal("fare_base"), currency), Money.of(rs.getBigDecimal("fare_per_km"), currency),
                        Money.of(rs.getBigDecimal("fare_minimum"), currency), rs.getBigDecimal("road_factor")),
                rs.getString("payment_status")));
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
