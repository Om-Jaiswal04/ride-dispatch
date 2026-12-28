package com.ridedispatch.user.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A stored refresh token. Only a SHA-256 hash of the token is kept, so a database leak does not leak usable
 * tokens. (A fast hash is correct here: the token is 256 bits of randomness, unlike a password, so it cannot be
 * brute-forced, and a deterministic hash allows an indexed lookup.)
 *
 * <p>Tokens form a <em>family</em> per login. Each refresh rotates the token: the old one is revoked and points to
 * its replacement. Presenting an already-revoked token means it was stolen or replayed, so the whole family is
 * revoked (OAuth 2.0 Security BCP, RFC 9700 §4.14).
 *
 * @param expiresAt       sliding expiry of this token
 * @param familyExpiresAt absolute session lifetime: rotation can never extend a session beyond this
 */
public record RefreshToken(
        UUID id,
        UUID userId,
        UUID familyId,
        String tokenHash,
        Instant createdAt,
        Instant expiresAt,
        Instant familyExpiresAt,
        @Nullable Instant revokedAt,
        @Nullable UUID replacedBy) {

    public enum Status {
        ACTIVE,
        EXPIRED,
        /** Already rotated or logged out: presenting it again is a replay. */
        REVOKED
    }

    public RefreshToken {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(familyId, "familyId");
        Objects.requireNonNull(tokenHash, "tokenHash");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(familyExpiresAt, "familyExpiresAt");
        if (expiresAt.isAfter(familyExpiresAt)) {
            throw new IllegalArgumentException("token cannot outlive its family");
        }
    }

    public Status statusAt(Instant now) {
        if (revokedAt != null) {
            return Status.REVOKED;
        }
        return now.isBefore(expiresAt) ? Status.ACTIVE : Status.EXPIRED;
    }
}
