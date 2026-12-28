package com.ridedispatch.location.domain;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.common.domain.GeoPoint;
import java.util.Objects;

/** A city's service area. The id is embedded in Redis keys as a cluster hash tag, so it is restricted to [a-z]. */
public record CityArea(String id, BoundingBox bounds) {

    public CityArea {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(bounds, "bounds");
        if (!id.matches("[a-z]{2,16}")) {
            throw new IllegalArgumentException("city id must be 2-16 lowercase letters");
        }
    }

    public boolean contains(GeoPoint point) {
        return bounds.contains(point);
    }
}
