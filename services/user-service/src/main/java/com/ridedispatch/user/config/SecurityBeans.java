package com.ridedispatch.user.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.RSAKey;
import com.ridedispatch.common.domain.Clocks;
import com.ridedispatch.user.adapter.out.security.SigningKeys;
import com.ridedispatch.user.application.AuthProperties;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthProperties.class)
class SecurityBeans {

    @Bean
    RSAKey signingKey(AuthProperties properties) {
        return SigningKeys.load(properties.signingKey());
    }

    /**
     * user-service owns the keys, so it validates its own tokens locally instead of fetching its own JWKS over HTTP.
     * Same validation rules as every other service.
     */
    @Bean
    JwtDecoder jwtDecoder(RSAKey signingKey, OAuth2TokenValidator<Jwt> rdJwtValidator) throws JOSEException {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(signingKey.toRSAPublicKey()).build();
        decoder.setJwtValidator(rdJwtValidator);
        return decoder;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    Clock clock() {
        return Clocks.microsecondUtc();
    }
}
