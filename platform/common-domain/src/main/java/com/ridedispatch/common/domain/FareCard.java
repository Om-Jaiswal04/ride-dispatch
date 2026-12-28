package com.ridedispatch.common.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * A rate card: {@code max(minimum, base + perKm × roadKm) × surge}, where {@code roadKm} is the straight-line distance
 * times {@code roadFactor} (a city-specific detour allowance until real routing exists).
 *
 * <p>pricing-service quotes with it; the quote carries the card, and trip-service stores it on the trip so the final
 * fare is computed with the rates the rider agreed to — never with rates that changed mid-ride.
 */
public record FareCard(Money base, Money perKm, Money minimum, BigDecimal roadFactor) {

    public FareCard {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(perKm, "perKm");
        Objects.requireNonNull(minimum, "minimum");
        Objects.requireNonNull(roadFactor, "roadFactor");
        if (!base.currency().equals(perKm.currency()) || !base.currency().equals(minimum.currency())) {
            throw new IllegalArgumentException("fare card amounts must share one currency");
        }
        if (base.isNegative() || perKm.isNegative() || minimum.isNegative()) {
            throw new IllegalArgumentException("fare card amounts must not be negative");
        }
        if (roadFactor.compareTo(BigDecimal.ONE) < 0 || roadFactor.compareTo(new BigDecimal("3")) > 0) {
            throw new IllegalArgumentException("road factor must be within [1, 3]");
        }
        if (roadFactor.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("road factor has at most 2 decimals");
        }
        roadFactor = roadFactor.setScale(2, RoundingMode.UNNECESSARY);
    }

    public java.util.Currency currency() {
        return base.currency();
    }

    /** Estimated road distance for a straight-line distance. */
    public double roadMeters(double straightLineMeters) {
        if (straightLineMeters < 0 || !Double.isFinite(straightLineMeters)) {
            throw new IllegalArgumentException("distance must be a non-negative number");
        }
        return straightLineMeters * roadFactor.doubleValue();
    }

    public Money fare(double straightLineMeters, BigDecimal surgeMultiplier) {
        Objects.requireNonNull(surgeMultiplier, "surgeMultiplier");
        if (surgeMultiplier.compareTo(BigDecimal.ONE) < 0) {
            throw new IllegalArgumentException("surge multiplier must be >= 1");
        }
        BigDecimal km = BigDecimal.valueOf(roadMeters(straightLineMeters)).divide(BigDecimal.valueOf(1000), 3, RoundingMode.HALF_EVEN);
        Money distanceFare = base.plus(perKm.times(km));
        Money atLeastMinimum = distanceFare.isGreaterThan(minimum) ? distanceFare : minimum;
        return atLeastMinimum.times(surgeMultiplier);
    }
}
