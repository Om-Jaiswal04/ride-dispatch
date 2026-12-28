package com.ridedispatch.quote;

import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A price offered to one rider for one ride, valid until {@code expiresAt}. Everything trip-service needs to create the
 * trip is inside, so it never has to call pricing-service: the signature guarantees pricing-service issued exactly
 * these values.
 *
 * @param pickupCell     H3 resolution-8 cell of the pickup (surge and demand are aggregated per cell)
 * @param fareCard       the rates the final fare will be computed with
 * @param estimatedFare  {@code fareCard.fare(straight-line distance, surgeMultiplier)} at quote time
 */
public record Quote(
        UUID quoteId,
        UUID riderId,
        String cityId,
        VehicleType vehicleType,
        GeoPoint pickup,
        GeoPoint dropoff,
        String pickupCell,
        FareCard fareCard,
        BigDecimal surgeMultiplier,
        Money estimatedFare,
        Instant issuedAt,
        Instant expiresAt) {

    public Quote {
        Objects.requireNonNull(quoteId, "quoteId");
        Objects.requireNonNull(riderId, "riderId");
        Objects.requireNonNull(cityId, "cityId");
        Objects.requireNonNull(vehicleType, "vehicleType");
        Objects.requireNonNull(pickup, "pickup");
        Objects.requireNonNull(dropoff, "dropoff");
        Objects.requireNonNull(pickupCell, "pickupCell");
        Objects.requireNonNull(fareCard, "fareCard");
        Objects.requireNonNull(surgeMultiplier, "surgeMultiplier");
        Objects.requireNonNull(estimatedFare, "estimatedFare");
        Objects.requireNonNull(issuedAt, "issuedAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (!cityId.matches("[a-z]{2,16}")) {
            throw new IllegalArgumentException("invalid city id");
        }
        if (!pickupCell.matches("[0-9a-f]{15}")) {
            throw new IllegalArgumentException("invalid H3 cell");
        }
        if (surgeMultiplier.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("surge multiplier has at most 2 decimals");
        }
        surgeMultiplier = surgeMultiplier.setScale(2, java.math.RoundingMode.UNNECESSARY);
        if (surgeMultiplier.compareTo(BigDecimal.ONE) < 0 || surgeMultiplier.compareTo(new BigDecimal("5")) > 0) {
            throw new IllegalArgumentException("surge multiplier must be within [1, 5]");
        }
        if (!estimatedFare.currency().equals(fareCard.currency())) {
            throw new IllegalArgumentException("fare and fare card currencies differ");
        }
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("a quote must expire after it is issued");
        }
    }

    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
