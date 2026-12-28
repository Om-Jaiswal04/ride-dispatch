package com.ridedispatch.common.domain;

/**
 * An immutable WGS-84 coordinate.
 *
 * @param lat latitude in degrees, {@code [-90, 90]}
 * @param lng longitude in degrees, {@code [-180, 180]}
 */
public record GeoPoint(double lat, double lng) {

    /** IUGG mean Earth radius, the conventional value for haversine distances. */
    public static final double EARTH_MEAN_RADIUS_METERS = 6_371_008.8;

    public GeoPoint {
        if (!Double.isFinite(lat) || lat < -90.0 || lat > 90.0) {
            throw new IllegalArgumentException("latitude must be within [-90, 90] but was " + lat);
        }
        if (!Double.isFinite(lng) || lng < -180.0 || lng > 180.0) {
            throw new IllegalArgumentException("longitude must be within [-180, 180] but was " + lng);
        }
    }

    public static GeoPoint of(double lat, double lng) {
        return new GeoPoint(lat, lng);
    }

    /**
     * Great-circle distance using the haversine formula. Accurate to ~0.5% versus the ellipsoid, which is far
     * below the error of any straight-line ETA estimate built on top of it.
     */
    public double distanceMetersTo(GeoPoint other) {
        double phi1 = Math.toRadians(lat);
        double phi2 = Math.toRadians(other.lat);
        double deltaPhi = phi2 - phi1;
        double deltaLambda = Math.toRadians(other.lng - lng);

        double sinHalfDeltaPhi = Math.sin(deltaPhi / 2);
        double sinHalfDeltaLambda = Math.sin(deltaLambda / 2);
        double a = sinHalfDeltaPhi * sinHalfDeltaPhi
                + Math.cos(phi1) * Math.cos(phi2) * sinHalfDeltaLambda * sinHalfDeltaLambda;
        // Floating-point error can push 'a' marginally above 1 for antipodal points; clamp before asin.
        return 2 * EARTH_MEAN_RADIUS_METERS * Math.asin(Math.sqrt(Math.min(1.0, a)));
    }
}
