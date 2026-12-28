package com.ridedispatch.trip.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Remembers which trip a rider's Idempotency-Key produced. */
public interface IdempotencyKeyRepository {

    record StoredKey(String requestHash, UUID tripId) {
    }

    Optional<StoredKey> find(UUID riderId, String key);

    /** @throws DuplicateIdempotencyKeyException if the key was recorded concurrently */
    void insert(UUID riderId, String key, String requestHash, UUID tripId, Instant createdAt);

    int deleteCreatedBefore(Instant cutoff);
}
