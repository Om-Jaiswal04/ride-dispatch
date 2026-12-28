package com.ridedispatch.pricing.domain;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import java.util.Currency;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** A served city as pricing sees it: its area and one rate card per vehicle type, all in the city's currency. */
public record PricingCity(String id, Currency currency, BoundingBox bounds, Map<VehicleType, FareCard> fareCards) {

    public PricingCity {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(bounds, "bounds");
        if (!id.matches("[a-z]{2,16}")) {
            throw new IllegalArgumentException("city id must be 2-16 lowercase letters");
        }
        EnumMap<VehicleType, FareCard> copy = new EnumMap<>(VehicleType.class);
        copy.putAll(fareCards);
        for (VehicleType type : VehicleType.values()) {
            FareCard card = copy.get(type);
            if (card == null) {
                throw new IllegalArgumentException("city " + id + " has no fare card for " + type);
            }
            if (!card.currency().equals(currency)) {
                throw new IllegalArgumentException("city " + id + " fare card for " + type + " is not in " + currency);
            }
        }
        fareCards = Map.copyOf(copy);
    }

    public boolean serves(GeoPoint point) {
        return bounds.contains(point);
    }

    public FareCard fareCard(VehicleType type) {
        return Objects.requireNonNull(fareCards.get(type));
    }
}
