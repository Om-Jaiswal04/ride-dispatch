package com.ridedispatch.common.security;

import com.ridedispatch.common.jwt.RdClaims;

import com.ridedispatch.common.domain.Role;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Maps the {@code roles} claim to {@code ROLE_*} authorities. Unknown role names are ignored rather than
 * trusted, so a token can never grant a role this code base does not define.
 */
public final class JwtRolesAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        return new JwtAuthenticationToken(jwt, authorities(jwt), jwt.getSubject());
    }

    static Collection<GrantedAuthority> authorities(Jwt jwt) {
        List<String> names = jwt.hasClaim(RdClaims.ROLES) ? jwt.getClaimAsStringList(RdClaims.ROLES) : List.of();
        List<GrantedAuthority> authorities = new ArrayList<>();
        if (names == null) {
            return authorities;
        }
        for (Role role : Role.values()) {
            if (names.contains(role.name())) {
                authorities.add(new SimpleGrantedAuthority(Roles.authority(role)));
            }
        }
        return authorities;
    }
}
