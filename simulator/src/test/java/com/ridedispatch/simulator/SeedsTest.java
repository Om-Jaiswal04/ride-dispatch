package com.ridedispatch.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import org.junit.jupiter.api.Test;

class SeedsTest {

    /** Chi-square over 10 deciles of the FIRST draw of 5,000 consecutive entities (9 d.o.f.; 27.9 = p 0.001). */
    private static double chiSquareOfFirstDraws(java.util.function.LongUnaryOperator seedOf) {
        int[] deciles = new int[10];
        for (int i = 0; i < 5_000; i++) {
            deciles[(int) (new Random(seedOf.applyAsLong(i)).nextDouble() * 10)]++;
        }
        double chi = 0;
        for (int observed : deciles) {
            chi += Math.pow(observed - 500, 2) / 500;
        }
        return chi;
    }

    @Test
    void firstDrawsOfConsecutiveEntitiesAreUniform() {
        assertThat(chiSquareOfFirstDraws(i -> 42L * 1_000_003 + i)).as("the old seeding: badly non-uniform").isGreaterThan(1_000);
        for (Seeds.Stream stream : Seeds.Stream.values()) {
            assertThat(chiSquareOfFirstDraws(i -> Seeds.of(42, stream, i))).as(stream.name()).isLessThan(27.9);
        }
    }

    @Test
    void seedsAreReproducibleAndStreamsIndependent() {
        assertThat(Seeds.of(42, Seeds.Stream.RIDER, 7)).isEqualTo(Seeds.of(42, Seeds.Stream.RIDER, 7));
        assertThat(Seeds.of(42, Seeds.Stream.RIDER, 7)).isNotEqualTo(Seeds.of(42, Seeds.Stream.DRIVER_WALK, 7));
        assertThat(Seeds.of(42, Seeds.Stream.RIDER, 7)).isNotEqualTo(Seeds.of(43, Seeds.Stream.RIDER, 7));
    }

    @Test
    void steadyRidersFirstRequestsSpreadOut() {
        // The bug that hid in plain sight: 100 riders' initial exponential gaps (mean 120 s).
        double min = Double.MAX_VALUE;
        double max = 0;
        for (int i = 0; i < 100; i++) {
            double gap = -Math.log(1 - new Random(Seeds.of(42, Seeds.Stream.RIDER, i)).nextDouble()) * 120;
            min = Math.min(min, gap);
            max = Math.max(max, gap);
        }
        assertThat(max - min).as("seconds between the first and last first request").isGreaterThan(300);
    }
}
