package com.ridedispatch.common.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;

class RdJwtValidatorsTest {

    private static final String ISSUER = "https://user-service.ride-dispatch.internal";
    private final OAuth2TokenValidator<Jwt> validator = RdJwtValidators.create(ISSUER, "ride-dispatch");

    private boolean valid(UnaryOperator<Jwt.Builder> customizer) {
        Instant now = Instant.now();
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256")
                .issuer(ISSUER).audience(List.of("ride-dispatch")).subject(UUID.randomUUID().toString())
                .issuedAt(now).notBefore(now).expiresAt(now.plusSeconds(900));
        return !validator.validate(customizer.apply(builder).build()).hasErrors();
    }

    @Test
    void acceptsAWellFormedToken() {
        assertThat(valid(b -> b)).isTrue();
        assertThat(valid(b -> b.audience(List.of("other", "ride-dispatch")))).as("one of several audiences").isTrue();
    }

    @Test
    void rejectsWrongIssuerOrAudience() {
        assertThat(valid(b -> b.issuer("https://evil.example"))).isFalse();
        assertThat(valid(b -> b.audience(List.of("other")))).isFalse();
        assertThat(valid(b -> b.claims(c -> c.remove("aud")))).isFalse();
    }

    @Test
    void rejectsNonUuidOrMissingSubject() {
        assertThat(valid(b -> b.subject("admin"))).isFalse();
        assertThat(valid(b -> b.claims(c -> c.remove("sub")))).isFalse();
    }

    @Test
    void rejectsExpiredTokensBeyondClockSkew() {
        Instant past = Instant.now().minusSeconds(3600);
        assertThat(valid(b -> b.issuedAt(past).notBefore(past).expiresAt(Instant.now().minusSeconds(30))))
                .as("within the 60 s skew allowance").isTrue();
        assertThat(valid(b -> b.issuedAt(past).notBefore(past).expiresAt(Instant.now().minusSeconds(120)))).isFalse();
    }
}
