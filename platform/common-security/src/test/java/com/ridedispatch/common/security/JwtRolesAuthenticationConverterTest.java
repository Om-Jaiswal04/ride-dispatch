package com.ridedispatch.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class JwtRolesAuthenticationConverterTest {

    private static Jwt.Builder jwt() {
        return Jwt.withTokenValue("t").header("alg", "RS256").subject("00000000-0000-7000-8000-000000000001")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
    }

    @Test
    void mapsKnownRolesToPrefixedAuthorities() {
        assertThat(JwtRolesAuthenticationConverter.authorities(jwt().claim("roles", List.of("RIDER", "DRIVER")).build()))
                .extracting(GrantedAuthority::getAuthority).containsExactlyInAnyOrder("ROLE_RIDER", "ROLE_DRIVER");
    }

    @Test
    void missingOrForeignRolesGrantNothing() {
        assertThat(JwtRolesAuthenticationConverter.authorities(jwt().build())).isEmpty();
        assertThat(JwtRolesAuthenticationConverter.authorities(jwt().claim("roles", List.of("ROLE_RIDER", "admin")).build()))
                .isEmpty();
    }

    @Test
    void principalNameIsTheSubject() {
        assertThat(new JwtRolesAuthenticationConverter().convert(jwt().build()).getName())
                .isEqualTo("00000000-0000-7000-8000-000000000001");
    }
}
