package com.ridedispatch.user.adapter.out.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.ridedispatch.common.domain.Ids;
import com.ridedispatch.common.jwt.RdClaims;
import com.ridedispatch.common.security.RdJwtProperties;
import com.ridedispatch.user.application.AccessTokenIssuer;
import com.ridedispatch.user.application.AuthProperties;
import com.ridedispatch.user.domain.User;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.ridedispatch.common.domain.Role;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/** Mints RS256 access tokens. Claims: iss, aud, sub (user id), iat, nbf, exp, jti, roles, vehicle_type (drivers); header kid. */
@Component
class NimbusAccessTokenIssuer implements AccessTokenIssuer {

    private final JwtEncoder encoder;
    private final String keyId;
    private final RdJwtProperties jwtProperties;
    private final Duration ttl;
    private final Clock clock;

    NimbusAccessTokenIssuer(RSAKey signingKey, RdJwtProperties jwtProperties, AuthProperties authProperties, Clock clock) {
        this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(signingKey)));
        this.keyId = signingKey.getKeyID();
        this.jwtProperties = jwtProperties;
        this.ttl = authProperties.accessTokenTtl();
        this.clock = clock;
    }

    @Override
    public AccessToken issue(User user) {
        JwtClaimsSet.Builder claims = baseClaims(user.id().toString(), List.of(user.role().name()));
        if (user.vehicle() != null) {
            claims.claim(RdClaims.VEHICLE_TYPE, user.vehicle().type().name());
        }
        return sign(claims);
    }

    @Override
    public AccessToken issueForClient(UUID subject, String clientId, Set<Role> roles) {
        return sign(baseClaims(subject.toString(), roles.stream().map(Role::name).sorted().toList())
                .claim(RdClaims.CLIENT_ID, clientId));
    }

    private JwtClaimsSet.Builder baseClaims(String subject, List<String> roles) {
        Instant now = clock.instant();
        return JwtClaimsSet.builder()
                .issuer(jwtProperties.issuer())
                .audience(List.of(jwtProperties.audience()))
                .subject(subject)
                .issuedAt(now)
                .notBefore(now)
                .expiresAt(now.plus(ttl))
                .id(Ids.newId(clock).toString())
                .claim(RdClaims.ROLES, roles);
    }

    private AccessToken sign(JwtClaimsSet.Builder claims) {
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        return new AccessToken(encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue(), ttl);
    }
}
