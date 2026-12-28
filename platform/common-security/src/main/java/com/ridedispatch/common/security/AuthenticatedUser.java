package com.ridedispatch.common.security;

import com.ridedispatch.common.domain.Role;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The caller, as established by a validated JWT. Declare it as a controller method parameter to receive it.
 *
 * @param id    the user id ({@code sub} claim)
 * @param roles roles granted by the token
 */
public record AuthenticatedUser(UUID id, Set<Role> roles) {

    public AuthenticatedUser {
        Objects.requireNonNull(id, "id");
        roles = Set.copyOf(roles);
    }

    public boolean hasRole(Role role) {
        return roles.contains(role);
    }
}
