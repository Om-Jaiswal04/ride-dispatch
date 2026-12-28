package com.ridedispatch.user.application;

import java.nio.file.Path;
import com.ridedispatch.common.domain.Role;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.auth.*} settings. Issuer and audience come from {@code rd.security.jwt.*} so issuing and validating
 * can never disagree.
 *
 * @param accessTokenTtl     short on purpose: access tokens cannot be revoked, so their lifetime bounds the damage
 * @param refreshTokenTtl    sliding expiry of each refresh token
 * @param sessionMaxLifetime absolute cap per login, however often the client refreshes
 * @param signingKey         RS256 private key (PKCS#8 PEM) or an ephemeral dev key
 * @param clients            service clients allowed to use the OAuth2 client-credentials grant
 * @param bootstrapOperator  an operator account to provision at startup if absent (local development and demos)
 */
@ConfigurationProperties("rd.auth")
public record AuthProperties(
        @DefaultValue("15m") Duration accessTokenTtl,
        @DefaultValue("7d") Duration refreshTokenTtl,
        @DefaultValue("30d") Duration sessionMaxLifetime,
        @DefaultValue SigningKey signingKey,
        @DefaultValue List<ServiceClient> clients,
        @Nullable BootstrapOperator bootstrapOperator) {

    public AuthProperties {
        for (ServiceClient client : clients) {
            if (client.roles().isEmpty() || client.roles().stream().anyMatch(Role::isUserRole)) {
                throw new IllegalStateException("service client " + client.id() + " must have only service roles");
            }
            if (!client.secret().matches("^\\{[a-z0-9]+}.+")) {
                throw new IllegalStateException("service client " + client.id()
                        + " secret must be encoded with an algorithm prefix, e.g. {bcrypt}...");
            }
        }
    }

    /** Credentials of the operator account provisioned at startup; the password is hashed before it is stored. */
    public record BootstrapOperator(String name, String email, String phone, String password) {

        public BootstrapOperator {
            if (password == null || password.length() < 10) {
                throw new IllegalStateException("bootstrap operator password must have at least 10 characters");
            }
        }

        @Override
        public String toString() {
            return "BootstrapOperator[email=" + email + "]";
        }
    }

    /**
     * @param secret encoded secret with algorithm prefix: {@code {bcrypt}...}; {@code {noop}...} only for local dev
     */
    public record ServiceClient(String id, String secret, Set<Role> roles) {

        @Override
        public String toString() {
            return "ServiceClient[id=" + id + ", roles=" + roles + "]";
        }
    }

    /**
     * @param privateKeyPath PKCS#8 PEM file; required unless {@code ephemeral} is set
     * @param ephemeral      generate a throwaway key at startup (local dev only: tokens die on restart and
     *                       cannot be shared across instances)
     */
    public record SigningKey(@Nullable Path privateKeyPath, @DefaultValue("false") boolean ephemeral) {
    }
}
