package com.ridedispatch.trip.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.trip.domain.City;
import java.util.Optional;

/** The cities the platform operates in. */
public interface ServiceAreas {

    Optional<City> cityServing(GeoPoint point);

    Optional<City> city(String id);
}
