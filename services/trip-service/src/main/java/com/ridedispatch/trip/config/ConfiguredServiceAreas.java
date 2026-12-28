package com.ridedispatch.trip.config;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.trip.application.ServiceAreas;
import com.ridedispatch.trip.domain.City;
import java.util.List;
import java.util.Optional;

/** Service areas from configuration. A linear scan is fine for tens of cities; an R-tree would be the next step. */
final class ConfiguredServiceAreas implements ServiceAreas {

    private final List<City> cities;

    ConfiguredServiceAreas(List<City> cities) {
        this.cities = List.copyOf(cities);
    }

    @Override
    public Optional<City> city(String id) {
        return cities.stream().filter(c -> c.id().equals(id)).findFirst();
    }

    @Override
    public Optional<City> cityServing(GeoPoint point) {
        return cities.stream().filter(c -> c.serves(point)).findFirst();
    }
}
