package com.ridedispatch.common.security;

import com.ridedispatch.common.domain.Role;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.jwt.RdClaims;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** Resolves {@link AuthenticatedUser} controller parameters from the validated JWT in the security context. */
final class AuthenticatedUserArgumentResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == AuthenticatedUser.class;
    }

    @Override
    public AuthenticatedUser resolveArgument(
            MethodParameter parameter,
            @Nullable ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            @Nullable WebDataBinderFactory binderFactory) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()) {
            // Reached only if an endpoint asking for a user was (mis)configured as public.
            throw new AuthenticationCredentialsNotFoundException("No authenticated user");
        }
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (GrantedAuthority authority : jwt.getAuthorities()) {
            for (Role role : Role.values()) {
                if (Roles.authority(role).equals(authority.getAuthority())) {
                    roles.add(role);
                }
            }
        }
        return new AuthenticatedUser(UUID.fromString(jwt.getToken().getSubject()), roles, vehicleType(jwt));
    }

    /** An unknown or malformed claim value is treated as absent, never trusted. */
    private static @Nullable VehicleType vehicleType(JwtAuthenticationToken jwt) {
        String claim = jwt.getToken().getClaimAsString(RdClaims.VEHICLE_TYPE);
        if (claim == null) {
            return null;
        }
        for (VehicleType type : VehicleType.values()) {
            if (type.name().equals(claim)) {
                return type;
            }
        }
        return null;
    }
}
