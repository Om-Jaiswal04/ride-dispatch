package com.ridedispatch.user.application;

import java.nio.file.Path;
import java.time.Duration;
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
 */
@ConfigurationProperties("rd.auth")
public record AuthProperties(
        @DefaultValue("15m") Duration accessTokenTtl,
        @DefaultValue("7d") Duration refreshTokenTtl,
        @DefaultValue("30d") Duration sessionMaxLifetime,
        @DefaultValue SigningKey signingKey) {

    /**
     * @param privateKeyPath PKCS#8 PEM file; required unless {@code ephemeral} is set
     * @param ephemeral      generate a throwaway key at startup (local dev only: tokens die on restart and
     *                       cannot be shared across instances)
     */
    public record SigningKey(@Nullable Path privateKeyPath, @DefaultValue("false") boolean ephemeral) {
    }
}
