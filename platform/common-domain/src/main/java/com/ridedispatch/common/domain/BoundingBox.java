package com.ridedispatch.common.domain;

/** A lat/lng rectangle (inclusive); a deliberately simple service-area shape. Cities crossing the antimeridian are not supported. */
public record BoundingBox(double minLat, double minLng, double maxLat, double maxLng) {

    public BoundingBox {
        GeoPoint.of(minLat, minLng);   // range checks
        GeoPoint.of(maxLat, maxLng);
        if (minLat >= maxLat || minLng >= maxLng) {
            throw new IllegalArgumentException("bounding box min must be below max");
        }
    }

    public boolean contains(GeoPoint p) {
        return p.lat() >= minLat && p.lat() <= maxLat && p.lng() >= minLng && p.lng() <= maxLng;
    }
}
