package com.ridedispatch.trip.adapter.out.persistence;

import com.ridedispatch.trip.application.DuplicateIdempotencyKeyException;
import com.ridedispatch.trip.application.IdempotencyKeyRepository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcIdempotencyKeyRepository implements IdempotencyKeyRepository {

    private final JdbcClient jdbc;

    JdbcIdempotencyKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<StoredKey> find(UUID riderId, String key) {
        return jdbc.sql("SELECT request_hash, trip_id FROM idempotency_keys WHERE rider_id = :riderId AND key = :key")
                .param("riderId", riderId).param("key", key)
                .query((rs, row) -> new StoredKey(rs.getString("request_hash"), rs.getObject("trip_id", UUID.class)))
                .optional();
    }

    @Override
    public void insert(UUID riderId, String key, String requestHash, UUID tripId, Instant createdAt) {
        try {
            jdbc.sql("INSERT INTO idempotency_keys (rider_id, key, request_hash, trip_id, created_at) "
                            + "VALUES (:riderId, :key, :hash, :tripId, :createdAt)")
                    .param("riderId", riderId).param("key", key).param("hash", requestHash).param("tripId", tripId)
                    .param("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new DuplicateIdempotencyKeyException(e);
        }
    }

    @Override
    public int deleteCreatedBefore(Instant cutoff) {
        return jdbc.sql("DELETE FROM idempotency_keys WHERE created_at < :cutoff")
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC)).update();
    }
}
