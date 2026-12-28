package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import java.util.Currency;
import java.util.Objects;

/**
 * A served city: its area, its currency and the late-cancellation fee. (Rates live in pricing-service; each trip
 * carries the rate card from the rider's quote.)
 */
public record City(String id, Currency currency, BoundingBox bounds, Money cancellationFee) {

    public City {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(bounds, "bounds");
        if (!id.matches("[a-z]{2,16}")) {
            throw new IllegalArgumentException("city id must be 2-16 lowercase letters (it is used in Redis keys)");
        }
        Objects.requireNonNull(cancellationFee, "cancellationFee");
        if (!cancellationFee.currency().equals(currency) || cancellationFee.isNegative()) {
            throw new IllegalArgumentException("city " + id + " cancellation fee must be a non-negative amount in " + currency);
        }
    }

    public boolean serves(GeoPoint point) {
        return bounds.contains(point);
    }
}
