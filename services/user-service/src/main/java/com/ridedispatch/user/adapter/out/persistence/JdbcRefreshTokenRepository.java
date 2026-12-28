package com.ridedispatch.user.adapter.out.persistence;

import com.ridedispatch.user.application.RefreshTokenRepository;
import com.ridedispatch.user.domain.RefreshToken;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcRefreshTokenRepository implements RefreshTokenRepository {

    private static final String COLUMNS =
            "id, user_id, family_id, token_hash, created_at, expires_at, family_expires_at, revoked_at, replaced_by";

    private final JdbcClient jdbc;

    JdbcRefreshTokenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(RefreshToken token) {
        jdbc.sql("INSERT INTO refresh_tokens (" + COLUMNS + ") VALUES "
                        + "(:id, :userId, :familyId, :tokenHash, :createdAt, :expiresAt, :familyExpiresAt, :revokedAt, :replacedBy)")
                .param("id", token.id())
                .param("userId", token.userId())
                .param("familyId", token.familyId())
                .param("tokenHash", token.tokenHash())
                .param("createdAt", utc(token.createdAt()))
                .param("expiresAt", utc(token.expiresAt()))
                .param("familyExpiresAt", utc(token.familyExpiresAt()))
                .param("revokedAt", utcOrNull(token.revokedAt()))
                .param("replacedBy", token.replacedBy())
                .update();
    }

    @Override
    public Optional<RefreshToken> findByHashForUpdate(String tokenHash) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM refresh_tokens WHERE token_hash = :hash FOR UPDATE")
                .param("hash", tokenHash).query(JdbcRefreshTokenRepository::map).optional();
    }

    @Override
    public void markRotated(UUID id, Instant revokedAt, UUID replacedBy) {
        int updated = jdbc.sql("UPDATE refresh_tokens SET revoked_at = :at, replaced_by = :next WHERE id = :id AND revoked_at IS NULL")
                .param("at", utc(revokedAt)).param("next", replacedBy).param("id", id).update();
        if (updated != 1) {
            // Impossible while the caller holds the row lock on an active token; fail loudly if that assumption breaks.
            throw new IllegalStateException("refresh token " + id + " was not active when rotated");
        }
    }

    @Override
    public int revokeFamily(UUID familyId, Instant revokedAt) {
        return jdbc.sql("UPDATE refresh_tokens SET revoked_at = :at WHERE family_id = :family AND revoked_at IS NULL")
                .param("at", utc(revokedAt)).param("family", familyId).update();
    }

    @Override
    public int deleteFamiliesExpiredBefore(Instant cutoff) {
        return jdbc.sql("DELETE FROM refresh_tokens WHERE family_expires_at < :cutoff").param("cutoff", utc(cutoff)).update();
    }

    private static RefreshToken map(ResultSet rs, int row) throws SQLException {
        OffsetDateTime revokedAt = rs.getObject("revoked_at", OffsetDateTime.class);
        return new RefreshToken(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getObject("family_id", UUID.class),
                rs.getString("token_hash"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                rs.getObject("family_expires_at", OffsetDateTime.class).toInstant(),
                revokedAt == null ? null : revokedAt.toInstant(),
                rs.getObject("replaced_by", UUID.class));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static @Nullable OffsetDateTime utcOrNull(@Nullable Instant instant) {
        return instant == null ? null : utc(instant);
    }
}
