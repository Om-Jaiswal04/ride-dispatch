package com.ridedispatch.common.security;

/** Platform roles. Spring authorities are {@code ROLE_<name>}, so {@code @PreAuthorize("hasRole('RIDER')")} works. */
public enum Role {
    RIDER,
    DRIVER;

    public String authority() {
        return "ROLE_" + name();
    }
}
