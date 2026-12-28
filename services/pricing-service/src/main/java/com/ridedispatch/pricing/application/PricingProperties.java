package com.ridedispatch.pricing.application;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.pricing.domain.PricingCity;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.pricing.*}.
 *
 * @param quoteTtl           how long a quote can be used to request a ride
 * @param minTripMeters      shorter straight-line trips are refused
 * @param maxSurge           published multipliers are capped here (defence against a bad publish)
 * @param pickupSpeedMps     average approach speed for the pickup ETA
 * @param etaRadiusMeters    no ETA when the nearest available driver is farther than this
 * @param cities             service areas and rate cards; areas must match trip-service and location-service
 */
@ConfigurationProperties("rd.pricing")
public record PricingProperties(
        @DefaultValue("2m") Duration quoteTtl,
        @DefaultValue("300") double minTripMeters,
        @DefaultValue("3.00") BigDecimal maxSurge,
        @DefaultValue("6") double pickupSpeedMps,
        @DefaultValue("5000") double etaRadiusMeters,
        List<CityProperties> cities) {

    public record CityProperties(String id, String currency, Bounds bounds, BigDecimal roadFactor,
            Map<VehicleType, Rates> fareCards) {
    }

    public record Bounds(double minLat, double minLng, double maxLat, double maxLng) {
    }

    public record Rates(BigDecimal base, BigDecimal perKm, BigDecimal minimum) {
    }

    public List<PricingCity> pricingCities() {
        if (cities == null || cities.isEmpty()) {
            throw new IllegalStateException("rd.pricing.cities must define at least one city");
        }
        return cities.stream().map(c -> {
            Currency currency = Currency.getInstance(c.currency());
            Map<VehicleType, FareCard> cards = new EnumMap<>(VehicleType.class);
            c.fareCards().forEach((type, r) -> cards.put(type, new FareCard(Money.of(r.base(), currency),
                    Money.of(r.perKm(), currency), Money.of(r.minimum(), currency), c.roadFactor())));
            return new PricingCity(c.id(), currency,
                    new BoundingBox(c.bounds().minLat(), c.bounds().minLng(), c.bounds().maxLat(), c.bounds().maxLng()), cards);
        }).toList();
    }
}
