package com.ridedispatch.pricing.adapter.out.h3;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.pricing.application.Cells;
import com.uber.h3core.H3Core;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class H3Cells implements Cells {

    private final H3Core h3;

    H3Cells(H3Core h3) {
        this.h3 = h3;
    }

    @Override
    public String cellOf(GeoPoint point) {
        return h3.latLngToCellAddress(point.lat(), point.lng(), RESOLUTION);
    }

    @Override
    public List<String> disk(String cell) {
        return h3.gridDisk(cell, 1);
    }
}
