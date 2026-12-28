package com.ridedispatch.common.security;

import com.ridedispatch.common.domain.Role;
import com.ridedispatch.common.domain.VehicleType;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The caller, as established by a validated JWT. Declare it as a controller method parameter to receive it.
 *
 * @param id          the user id ({@code sub} claim)
 * @param roles       roles granted by the token
 * @param vehicleType drivers only: the registered vehicle class ({@code vehicle_type} claim)
 */
public record AuthenticatedUser(UUID id, Set<Role> roles, @Nullable VehicleType vehicleType) {

    public AuthenticatedUser {
        Objects.requireNonNull(id, "id");
        roles = Set.copyOf(roles);
    }

    public boolean hasRole(Role role) {
        return roles.contains(role);
    }
}
