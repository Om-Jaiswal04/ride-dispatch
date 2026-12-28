package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.BoundingBox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PricingAndAreaTest {

    private static final FareCard ECONOMY = new FareCard(Money.of("40.00", "INR"), Money.of("12.00", "INR"), Money.of("60.00", "INR"));

    @Test
    void fareIsBasePlusDistanceTimesSurge() {
        // 40 + 12 × 10 km = 160
        assertThat(ECONOMY.estimate(10_000, BigDecimal.ONE)).isEqualTo(Money.of("160.00", "INR"));
        assertThat(ECONOMY.estimate(10_000, new BigDecimal("1.50"))).isEqualTo(Money.of("240.00", "INR"));
        // 40 + 12 × 3.333 km = 79.996 -> 80.00 (HALF_EVEN at the currency scale)
        assertThat(ECONOMY.estimate(3_333, BigDecimal.ONE)).isEqualTo(Money.of("80.00", "INR"));
    }

    @Test
    void minimumFareApplies() {
        assertThat(ECONOMY.estimate(500, BigDecimal.ONE)).isEqualTo(Money.of("60.00", "INR"));
        assertThat(ECONOMY.estimate(500, new BigDecimal("2.00"))).as("surge applies on top of the minimum")
                .isEqualTo(Money.of("120.00", "INR"));
    }

    @Test
    void rejectsInvalidInputs() {
        assertThatIllegalArgumentException().isThrownBy(() -> ECONOMY.estimate(-1, BigDecimal.ONE));
        assertThatIllegalArgumentException().isThrownBy(() -> ECONOMY.estimate(Double.NaN, BigDecimal.ONE));
        assertThatIllegalArgumentException().isThrownBy(() -> ECONOMY.estimate(1000, new BigDecimal("0.99")));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new FareCard(Money.of("1", "INR"), Money.of("1", "USD"), Money.of("1", "INR")));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new FareCard(Money.of("-1", "INR"), Money.of("1", "INR"), Money.of("1", "INR")));
    }

    @Test
    void boundingBoxIsInclusiveAndValidated() {
        BoundingBox box = new BoundingBox(12.80, 77.40, 13.20, 77.85);
        assertThat(box.contains(GeoPoint.of(12.97, 77.59))).isTrue();
        assertThat(box.contains(GeoPoint.of(12.80, 77.40))).isTrue();
        assertThat(box.contains(GeoPoint.of(13.21, 77.59))).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> new BoundingBox(13, 77, 12, 78));
        assertThatIllegalArgumentException().isThrownBy(() -> new BoundingBox(-91, 77, 12, 78));
    }

    @Test
    void cityRequiresAFareCardForEveryVehicleTypeInItsCurrency() {
        BoundingBox box = new BoundingBox(12.80, 77.40, 13.20, 77.85);
        Currency inr = Currency.getInstance("INR");
        assertThatIllegalArgumentException().isThrownBy(() -> new City("blr", inr, box, Map.of(VehicleType.ECONOMY, ECONOMY), Money.of("50", "INR")))
                .withMessageContaining("no fare card");
        FareCard usd = new FareCard(Money.of("1", "USD"), Money.of("1", "USD"), Money.of("1", "USD"));
        assertThatIllegalArgumentException().isThrownBy(() -> new City("blr", inr, box,
                Map.of(VehicleType.ECONOMY, ECONOMY, VehicleType.PREMIUM, ECONOMY, VehicleType.XL, usd), Money.of("50", "INR")));
        assertThatIllegalArgumentException().isThrownBy(() -> new City("BLR!", inr, box,
                Map.of(VehicleType.ECONOMY, ECONOMY, VehicleType.PREMIUM, ECONOMY, VehicleType.XL, ECONOMY), Money.of("50", "INR")));
        assertThatIllegalArgumentException().as("fee in another currency").isThrownBy(() -> new City("blr", inr, box,
                Map.of(VehicleType.ECONOMY, ECONOMY, VehicleType.PREMIUM, ECONOMY, VehicleType.XL, ECONOMY), Money.of("5", "USD")));
    }
}
