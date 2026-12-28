package com.ridedispatch.trip.config;

import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.trip.domain.City;
import com.ridedispatch.trip.domain.FareCard;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code rd.trips.cities}: served cities, bound from configuration and converted to domain objects at startup. */
@ConfigurationProperties("rd.trips")
record CitiesProperties(List<CityProperties> cities) {

    record CityProperties(String id, String currency, BoundsProperties bounds, Map<VehicleType, FareCardProperties> fareCards,
            BigDecimal cancellationFee) {
    }

    record BoundsProperties(double minLat, double minLng, double maxLat, double maxLng) {
    }

    record FareCardProperties(BigDecimal base, BigDecimal perKm, BigDecimal minimum) {
    }

    /** Converts and validates; any misconfiguration fails application startup instead of the first ride request. */
    List<City> toCities() {
        if (cities == null || cities.isEmpty()) {
            throw new IllegalStateException("rd.trips.cities must define at least one city");
        }
        List<City> result = cities.stream().map(CitiesProperties::toCity).toList();
        for (int i = 0; i < result.size(); i++) {
            for (int j = i + 1; j < result.size(); j++) {
                if (overlap(result.get(i).bounds(), result.get(j).bounds())) {
                    throw new IllegalStateException("service areas of " + result.get(i).id() + " and "
                            + result.get(j).id() + " overlap; every point must belong to at most one city");
                }
            }
        }
        if (result.stream().map(City::id).distinct().count() != result.size()) {
            throw new IllegalStateException("city ids must be unique");
        }
        return result;
    }

    private static City toCity(CityProperties p) {
        Currency currency = Currency.getInstance(p.currency());
        Map<VehicleType, FareCard> cards = new EnumMap<>(VehicleType.class);
        p.fareCards().forEach((type, card) -> cards.put(type, new FareCard(
                Money.of(card.base(), currency), Money.of(card.perKm(), currency), Money.of(card.minimum(), currency))));
        BoundsProperties b = p.bounds();
        if (p.cancellationFee() == null) {
            throw new IllegalStateException("city " + p.id() + " needs a cancellation-fee");
        }
        return new City(p.id(), currency, new BoundingBox(b.minLat(), b.minLng(), b.maxLat(), b.maxLng()), cards,
                Money.of(p.cancellationFee(), currency));
    }

    private static boolean overlap(BoundingBox a, BoundingBox b) {
        return a.minLat() <= b.maxLat() && b.minLat() <= a.maxLat() && a.minLng() <= b.maxLng() && b.minLng() <= a.maxLng();
    }
}
