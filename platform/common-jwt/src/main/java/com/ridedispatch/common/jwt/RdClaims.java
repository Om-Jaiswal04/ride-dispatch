package com.ridedispatch.common.jwt;

/** Claim names shared by the token issuer (user-service) and every resource server. */
public final class RdClaims {

    /** List of role names without prefix, e.g. {@code ["RIDER"]}. */
    public static final String ROLES = "roles";

    /** Drivers only: the {@code VehicleType} name of the driver's registered vehicle, e.g. {@code "ECONOMY"}. */
    public static final String VEHICLE_TYPE = "vehicle_type";

    /** Service tokens only: the OAuth2 client id (e.g. {@code dispatch-service}). */
    public static final String CLIENT_ID = "client_id";

    private RdClaims() {
    }
}
