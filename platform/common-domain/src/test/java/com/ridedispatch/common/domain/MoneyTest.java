package com.ridedispatch.common.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.math.BigDecimal;
import java.util.Currency;
import org.junit.jupiter.api.Test;

class MoneyTest {

    private static final Currency INR = Currency.getInstance("INR");

    @Test
    void normalizesToCurrencyScale() {
        assertThat(Money.of("10", "INR").amount()).isEqualByComparingTo("10.00").hasScaleOf(2);
        assertThat(Money.of("1500", "JPY").amount()).hasScaleOf(0);
    }

    @Test
    void equalityIgnoresInputScale() {
        assertThat(Money.of("10.0", "INR")).isEqualTo(Money.of("10.00", "INR")).hasSameHashCodeAs(Money.of("10", "INR"));
    }

    @Test
    void rejectsExcessPrecisionInsteadOfRoundingSilently() {
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of("10.005", "INR"))
                .withMessageContaining("more than 2 decimal places");
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of("1.5", "JPY"));
    }

    @Test
    void trailingZerosBeyondScaleAreNotExcessPrecision() {
        assertThat(Money.of("10.500", "INR")).isEqualTo(Money.of("10.50", "INR"));
    }

    @Test
    void rejectsCurrenciesWithoutMinorUnit() {
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of("1", "XXX"));
    }

    @Test
    void rejectsNulls() {
        assertThatNullPointerException().isThrownBy(() -> new Money(null, INR));
        assertThatNullPointerException().isThrownBy(() -> new Money(BigDecimal.ONE, null));
    }

    @Test
    void addsAndSubtracts() {
        Money a = Money.of("100.50", "INR");
        Money b = Money.of("0.75", "INR");
        assertThat(a.plus(b)).isEqualTo(Money.of("101.25", "INR"));
        assertThat(b.minus(a)).isEqualTo(Money.of("-99.75", "INR"));
        assertThat(b.minus(a).isNegative()).isTrue();
    }

    @Test
    void multiplicationUsesBankersRounding() {
        assertThat(Money.of("10.00", "INR").times(new BigDecimal("1.125"))).isEqualTo(Money.of("11.25", "INR"));
        // 5.025 -> 5.02 (round half to even), 5.035 -> 5.04
        assertThat(Money.of("10.05", "INR").times(new BigDecimal("0.5"))).isEqualTo(Money.of("5.02", "INR"));
        assertThat(Money.of("10.07", "INR").times(new BigDecimal("0.5"))).isEqualTo(Money.of("5.04", "INR"));
    }

    @Test
    void rejectsCrossCurrencyArithmeticAndComparison() {
        Money inr = Money.of("1", "INR");
        Money usd = Money.of("1", "USD");
        assertThatIllegalArgumentException().isThrownBy(() -> inr.plus(usd)).withMessageContaining("currency mismatch");
        assertThatIllegalArgumentException().isThrownBy(() -> inr.minus(usd));
        assertThatIllegalArgumentException().isThrownBy(() -> inr.isGreaterThan(usd));
    }

    @Test
    void comparesAndClassifies() {
        assertThat(Money.of("2", "INR").isGreaterThan(Money.of("1.99", "INR"))).isTrue();
        assertThat(Money.of("2", "INR").isGreaterThan(Money.of("2.00", "INR"))).isFalse();
        assertThat(Money.zero(INR).isZero()).isTrue();
        assertThat(Money.zero(INR).isNegative()).isFalse();
    }

    @Test
    void hasReadableToString() {
        assertThat(Money.of("42.5", "INR")).hasToString("INR 42.50");
    }
}
