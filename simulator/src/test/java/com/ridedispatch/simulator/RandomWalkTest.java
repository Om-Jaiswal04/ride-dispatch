package com.ridedispatch.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import org.junit.jupiter.api.Test;

class RandomWalkTest {

    private static final SimulatorProperties.Area AREA = new SimulatorProperties.Area(12.88, 77.50, 13.08, 77.72);

    @Test
    void staysInsideTheAreaAndMovesAtDrivingSpeeds() {
        for (long seed = 0; seed < 50; seed++) {
            RandomWalk walk = new RandomWalk(seed, AREA);
            GeoPoint previous = walk.position();
            for (int step = 0; step < 2_000; step++) {
                GeoPoint next = walk.step(4);
                assertThat(next.lat()).isBetween(AREA.minLat(), AREA.maxLat());
                assertThat(next.lng()).isBetween(AREA.minLng(), AREA.maxLng());
                assertThat(previous.distanceMetersTo(next)).as("≤ 14 m/s × 4 s (+ rounding)").isLessThanOrEqualTo(57);
                previous = next;
            }
        }
    }

    @Test
    void wireHeadingNeverReaches360() {
        assertThat(RandomWalk.wireHeading(359.97)).isEqualTo(0.0);
        assertThat(RandomWalk.wireHeading(359.94)).isEqualTo(359.9);
        assertThat(RandomWalk.wireHeading(0.04)).isEqualTo(0.0);
        for (double h = 0; h < 360; h += 0.013) {
            assertThat(RandomWalk.wireHeading(h)).isGreaterThanOrEqualTo(0).isLessThan(360);
        }
    }

    @Test
    void riderAndDriverPhonesNeverCollide() {
        for (int i = 0; i < 1000; i++) {
            assertThat(RiderAccount.of(i).phone()).isNotEqualTo(DriverAccount.of(i).phone()).matches("^\\+[1-9][0-9]{7,14}$");
        }
    }

    @Test
    void isDeterministicPerSeed() {
        RandomWalk a = new RandomWalk(7, AREA);
        RandomWalk b = new RandomWalk(7, AREA);
        for (int i = 0; i < 100; i++) {
            assertThat(a.step(4)).isEqualTo(b.step(4));
        }
    }

    @Test
    void accountsAreDeterministicValidAndUnique() {
        DriverAccount first = DriverAccount.of(0);
        DriverAccount big = DriverAccount.of(123_456_789);
        assertThat(first.phone()).matches("^\\+[1-9][0-9]{7,14}$");
        assertThat(big.phone()).matches("^\\+[1-9][0-9]{7,14}$").isNotEqualTo(first.phone());
        assertThat(big.plate()).matches("[A-Z0-9]{4,12}");
        assertThat(DriverAccount.of(42)).isEqualTo(DriverAccount.of(42));
        long economy = java.util.stream.IntStream.range(0, 1000).mapToObj(DriverAccount::of)
                .filter(a -> a.vehicleType().equals("ECONOMY")).count();
        assertThat(economy).isEqualTo(700);
    }
}
