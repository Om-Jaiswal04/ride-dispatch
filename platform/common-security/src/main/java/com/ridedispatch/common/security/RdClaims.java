package com.ridedispatch.common.security;

/** Claim names shared by the token issuer (user-service) and every resource server. */
public final class RdClaims {

    /** List of role names without prefix, e.g. {@code ["RIDER"]}. */
    public static final String ROLES = "roles";

    private RdClaims() {
    }
}
