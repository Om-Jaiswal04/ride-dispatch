package com.ridedispatch.common.domain;

/**
 * Platform roles. The names are a contract between the token issuer (user-service, {@code roles} claim) and
 * every resource server — never rename a constant.
 */
public enum Role {
    RIDER,
    DRIVER,
    /** Service role for dispatch-service (OAuth2 client credentials); never assignable to a user account. */
    DISPATCHER,
    /** Operations staff (live map, support). A person's account, but never self-service: provisioned by the platform. */
    OPERATOR;

    /** Roles held by a person's account (as opposed to a service client). */
    public boolean isUserRole() {
        return this == RIDER || this == DRIVER || this == OPERATOR;
    }

    /** Roles anyone may sign up with. */
    public boolean isSelfSignup() {
        return this == RIDER || this == DRIVER;
    }
}
