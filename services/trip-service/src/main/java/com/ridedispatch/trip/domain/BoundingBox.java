package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.GeoPoint;

/** A lat/lng rectangle; a deliberately simple service-area shape (no antimeridian-crossing cities). */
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
