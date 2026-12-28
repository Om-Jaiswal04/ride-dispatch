package com.ridedispatch.common.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class FareCardTest {

    private static final FareCard ECONOMY = new FareCard(Money.of("40", "INR"), Money.of("12", "INR"), Money.of("60", "INR"),
            new BigDecimal("1.35"));

    @Test
    void chargesBasePlusRoadDistanceWithAMinimumThenSurge() {
        // 10 km straight line -> 13.5 road km -> 40 + 12 x 13.5 = 202
        assertThat(ECONOMY.fare(10_000, BigDecimal.ONE)).isEqualTo(Money.of("202.00", "INR"));
        assertThat(ECONOMY.fare(10_000, new BigDecimal("1.50"))).isEqualTo(Money.of("303.00", "INR"));
        assertThat(ECONOMY.fare(500, BigDecimal.ONE)).as("minimum").isEqualTo(Money.of("60.00", "INR"));
        assertThat(ECONOMY.fare(500, new BigDecimal("2.00"))).as("surge applies to the minimum too").isEqualTo(Money.of("120.00", "INR"));
        assertThat(ECONOMY.roadMeters(1_000)).isEqualTo(1_350.0);
    }

    @Test
    void rejectsInconsistentCardsAndInputs() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new FareCard(Money.of("40", "INR"), Money.of("12", "USD"), Money.of("60", "INR"), BigDecimal.ONE));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new FareCard(Money.of("40", "INR"), Money.of("12", "INR"), Money.of("60", "INR"), new BigDecimal("0.9")));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new FareCard(Money.of("40", "INR"), Money.of("12", "INR"), Money.of("60", "INR"), new BigDecimal("1.355")));
        assertThatIllegalArgumentException().isThrownBy(() -> ECONOMY.fare(1_000, new BigDecimal("0.99")));
        assertThatIllegalArgumentException().isThrownBy(() -> ECONOMY.fare(Double.NaN, BigDecimal.ONE));
    }
}
