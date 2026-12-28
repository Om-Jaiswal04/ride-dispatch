package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.BoundingBox;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.util.Currency;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A served city: its area, its currency, a fare card per vehicle type and the late-cancellation fee.
 */
public record City(String id, Currency currency, BoundingBox bounds, Map<VehicleType, FareCard> fareCards, Money cancellationFee) {

    public City {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(bounds, "bounds");
        if (!id.matches("[a-z]{2,16}")) {
            throw new IllegalArgumentException("city id must be 2-16 lowercase letters (it is used in Redis keys)");
        }
        EnumMap<VehicleType, FareCard> copy = new EnumMap<>(VehicleType.class);
        copy.putAll(fareCards);
        for (VehicleType type : VehicleType.values()) {
            FareCard card = copy.get(type);
            if (card == null) {
                throw new IllegalArgumentException("city " + id + " has no fare card for " + type);
            }
            if (!card.base().currency().equals(currency)) {
                throw new IllegalArgumentException("city " + id + " fare card for " + type + " is not in " + currency);
            }
        }
        fareCards = Map.copyOf(copy);
        Objects.requireNonNull(cancellationFee, "cancellationFee");
        if (!cancellationFee.currency().equals(currency) || cancellationFee.isNegative()) {
            throw new IllegalArgumentException("city " + id + " cancellation fee must be a non-negative amount in " + currency);
        }
    }

    public boolean serves(GeoPoint point) {
        return bounds.contains(point);
    }

    public FareCard fareCard(VehicleType type) {
        return Optional.ofNullable(fareCards.get(type)).orElseThrow();
    }
}
