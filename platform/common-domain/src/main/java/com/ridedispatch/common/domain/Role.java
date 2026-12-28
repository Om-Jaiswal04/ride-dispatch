package com.ridedispatch.common.domain;

/**
 * Platform roles. The names are a contract between the token issuer (user-service, {@code roles} claim) and
 * every resource server — never rename a constant.
 */
public enum Role {
    RIDER,
    DRIVER
}
