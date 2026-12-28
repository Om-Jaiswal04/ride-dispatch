package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Interim pricing for Phase 1: {@code max(minimum, base + perKm × roadKm) × surge}. Phase 5 moves pricing (and
 * surge) to pricing-service with signed quotes; this class then becomes a fallback/estimate only.
 */
public record FareCard(Money base, Money perKm, Money minimum) {

    public FareCard {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(perKm, "perKm");
        Objects.requireNonNull(minimum, "minimum");
        if (!base.currency().equals(perKm.currency()) || !base.currency().equals(minimum.currency())) {
            throw new IllegalArgumentException("fare card amounts must share one currency");
        }
        if (base.isNegative() || perKm.isNegative() || minimum.isNegative()) {
            throw new IllegalArgumentException("fare card amounts must not be negative");
        }
    }

    public Money estimate(double roadDistanceMeters, BigDecimal surgeMultiplier) {
        if (roadDistanceMeters < 0 || !Double.isFinite(roadDistanceMeters)) {
            throw new IllegalArgumentException("distance must be a non-negative number");
        }
        if (surgeMultiplier.compareTo(BigDecimal.ONE) < 0) {
            throw new IllegalArgumentException("surge multiplier must be >= 1");
        }
        BigDecimal km = BigDecimal.valueOf(roadDistanceMeters).divide(BigDecimal.valueOf(1000), 3, RoundingMode.HALF_EVEN);
        Money distanceFare = base.plus(perKm.times(km));
        Money atLeastMinimum = distanceFare.isGreaterThan(minimum) ? distanceFare : minimum;
        return atLeastMinimum.times(surgeMultiplier);
    }
}
