-- user-service schema. Owned exclusively by the user_service role (database-per-service, ADR-010).

CREATE TABLE users (
    id            UUID         PRIMARY KEY,            -- UUIDv7
    role          VARCHAR(16)  NOT NULL CHECK (role IN ('RIDER', 'DRIVER')),
    name          VARCHAR(100) NOT NULL,
    email         VARCHAR(254) NOT NULL CHECK (email = lower(email)),  -- normalized by the application
    phone         VARCHAR(16)  NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL
);

-- Named constraints: the application maps a violation of each to a specific error code.
CREATE UNIQUE INDEX ux_users_email ON users (email);
CREATE UNIQUE INDEX ux_users_phone ON users (phone);

CREATE TABLE refresh_tokens (
    id                UUID        PRIMARY KEY,
    user_id           UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    family_id         UUID        NOT NULL,
    token_hash        CHAR(64)    NOT NULL,                -- hex SHA-256 of the token; the token itself is never stored
    created_at        TIMESTAMPTZ NOT NULL,
    expires_at        TIMESTAMPTZ NOT NULL,
    family_expires_at TIMESTAMPTZ NOT NULL,
    revoked_at        TIMESTAMPTZ,
    replaced_by       UUID,
    CHECK (expires_at <= family_expires_at)
);

CREATE UNIQUE INDEX ux_refresh_tokens_hash ON refresh_tokens (token_hash);
CREATE INDEX ix_refresh_tokens_family ON refresh_tokens (family_id);
CREATE INDEX ix_refresh_tokens_user ON refresh_tokens (user_id);
CREATE INDEX ix_refresh_tokens_family_expiry ON refresh_tokens (family_expires_at);   -- purge job
