package com.ridedispatch.common.security;

import com.ridedispatch.common.domain.Role;

/** Spring Security view of {@link Role}: authorities are {@code ROLE_<name>}, so {@code hasRole('RIDER')} works. */
public final class Roles {

    private static final String PREFIX = "ROLE_";

    private Roles() {
    }

    public static String authority(Role role) {
        return PREFIX + role.name();
    }
}
