package com.ridedispatch.pricing.application;

import com.ridedispatch.common.domain.GeoPoint;
import java.util.List;

/** The hexagonal grid surge is computed on (H3, resolution 8: ~0.74 km², edge ~460 m). */
public interface Cells {

    int RESOLUTION = 8;

    String cellOf(GeoPoint point);

    /** The cell and its ring-1 neighbours (normally 7 cells). */
    List<String> disk(String cell);
}
