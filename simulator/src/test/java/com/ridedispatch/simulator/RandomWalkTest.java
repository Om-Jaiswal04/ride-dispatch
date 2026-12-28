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
    void steeringDrivesStraightToTheTargetAndStopsOnIt() {
        RandomWalk walk = new RandomWalk(3, AREA);
        GeoPoint start = walk.position();
        GeoPoint target = GeoPoint.of(12.99, 77.61);
        walk.steerTowards(target, 12);
        double remaining = start.distanceMetersTo(target);
        int steps = 0;
        while (!walk.position().equals(target)) {
            GeoPoint before = walk.position();
            walk.step(4);
            double now = walk.position().distanceMetersTo(target);
            assertThat(before.distanceMetersTo(walk.position())).as("12 m/s x 4 s").isLessThanOrEqualTo(48.5);
            assertThat(now).as("always closer").isLessThan(remaining);
            remaining = now;
            assertThat(++steps).as("arrives (no orbiting)").isLessThan(2_000);
        }
        assertThat(steps).isCloseTo((int) Math.ceil(start.distanceMetersTo(target) / 48), org.assertj.core.data.Offset.offset(2));
        walk.step(4);
        assertThat(walk.position()).as("parked on the target").isEqualTo(target);

        walk.steerTowards(null, 0);
        walk.step(4);
        assertThat(walk.position()).as("wanders again").isNotEqualTo(target);
        assertThat(walk.position().lat()).isBetween(AREA.minLat(), AREA.maxLat());
    }

    @Test
    void headingPointsAtTheTarget() {
        RandomWalk walk = new RandomWalk(5, AREA);
        GeoPoint here = walk.position();
        walk.steerTowards(GeoPoint.of(here.lat() + 0.01, here.lng()), 10);   // due north
        walk.step(1);
        assertThat(walk.heading()).isCloseTo(0, org.assertj.core.data.Offset.offset(0.5));
        here = walk.position();
        walk.steerTowards(GeoPoint.of(here.lat(), here.lng() + 0.01), 10);   // due east
        walk.step(1);
        assertThat(walk.heading()).isCloseTo(90, org.assertj.core.data.Offset.offset(0.5));
    }

    @Test
    void aWrongStartCodeIsAlwaysWrongAndWellFormed() {
        for (int code = 0; code < 10_000; code++) {
            String c = String.format("%04d", code);
            assertThat(SimulatedDriver.wrongCode(c)).matches("[0-9]{4}").isNotEqualTo(c);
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
