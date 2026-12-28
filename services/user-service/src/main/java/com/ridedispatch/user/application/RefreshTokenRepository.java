package com.ridedispatch.user.application;

import com.ridedispatch.user.domain.RefreshToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Persistence port for refresh tokens. All methods must run inside the caller's transaction. */
public interface RefreshTokenRepository {

    void insert(RefreshToken token);

    /**
     * Finds a token by hash and <b>row-locks</b> it until the transaction ends, so two concurrent refreshes with the
     * same token are serialized: the second one sees the first one's rotation.
     */
    Optional<RefreshToken> findByHashForUpdate(String tokenHash);

    void markRotated(UUID id, Instant revokedAt, UUID replacedBy);

    /** Revokes every still-active token of the family; returns how many were revoked. */
    int revokeFamily(UUID familyId, Instant revokedAt);

    /** Deletes tokens whose whole session ended before {@code cutoff}; returns how many were deleted. */
    int deleteFamiliesExpiredBefore(Instant cutoff);
}
