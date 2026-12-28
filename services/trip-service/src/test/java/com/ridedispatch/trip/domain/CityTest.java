package com.ridedispatch.trip.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.ridedispatch.common.domain.BoundingBox;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import java.util.Currency;
import org.junit.jupiter.api.Test;

/** Rates moved to pricing-service (FareCard is tested in common-domain); a city keeps its area and fee. */
class CityTest {

    private static final BoundingBox BOX = new BoundingBox(12.80, 77.40, 13.20, 77.85);
    private static final Currency INR = Currency.getInstance("INR");

    @Test
    void boundingBoxIsInclusiveAndValidated() {
        assertThat(BOX.contains(GeoPoint.of(12.97, 77.59))).isTrue();
        assertThat(BOX.contains(GeoPoint.of(12.80, 77.40))).isTrue();
        assertThat(BOX.contains(GeoPoint.of(13.21, 77.59))).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> new BoundingBox(13, 77, 12, 78));
        assertThatIllegalArgumentException().isThrownBy(() -> new BoundingBox(-91, 77, 12, 78));
    }

    @Test
    void cityValidatesItsIdAndFee() {
        City blr = new City("blr", INR, BOX, Money.of("50", "INR"));
        assertThat(blr.serves(GeoPoint.of(12.97, 77.59))).isTrue();
        assertThatIllegalArgumentException().isThrownBy(() -> new City("BLR!", INR, BOX, Money.of("50", "INR")));
        assertThatIllegalArgumentException().as("fee in another currency").isThrownBy(() -> new City("blr", INR, BOX, Money.of("5", "USD")));
        assertThatIllegalArgumentException().isThrownBy(() -> new City("blr", INR, BOX, Money.of("-1", "INR")));
    }
}
