package com.ridedispatch.common.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class MutableClockTest {

    private static final Instant T0 = Instant.parse("2026-12-28T10:00:00Z");

    @Test
    void advancesOnlyForward() {
        MutableClock clock = new MutableClock(T0);
        clock.advance(Duration.ofDays(8));
        assertThat(clock.instant()).isEqualTo(T0.plus(Duration.ofDays(8)));
        assertThatIllegalArgumentException().isThrownBy(() -> clock.advance(Duration.ofSeconds(-1)));
    }

    @Test
    void holdsOnlyWholeMicroseconds() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-28T10:00:00.123456789Z"));
        assertThat(clock.instant()).isEqualTo(Instant.parse("2026-12-28T10:00:00.123456Z"));
        clock.set(Instant.parse("2026-12-28T11:00:00.000000999Z"));
        assertThat(clock.instant().getNano()).isZero();
    }

    @Test
    void zonedViewSharesTheSameTime() {
        MutableClock clock = new MutableClock(T0);
        Clock kolkata = clock.withZone(ZoneId.of("Asia/Kolkata"));
        clock.advance(Duration.ofMinutes(5));
        assertThat(kolkata.instant()).isEqualTo(T0.plusSeconds(300));
        assertThat(kolkata.getZone()).isEqualTo(ZoneId.of("Asia/Kolkata"));
    }
}
