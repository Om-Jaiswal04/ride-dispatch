package com.ridedispatch.common.domain;

/**
 * Platform roles. The names are a contract between the token issuer (user-service, {@code roles} claim) and
 * every resource server — never rename a constant.
 */
public enum Role {
    RIDER,
    DRIVER,
    /** Service role for dispatch-service (OAuth2 client credentials); never assignable to a user account. */
    DISPATCHER;

    /** Roles a person can sign up with. */
    public boolean isUserRole() {
        return this == RIDER || this == DRIVER;
    }
}
