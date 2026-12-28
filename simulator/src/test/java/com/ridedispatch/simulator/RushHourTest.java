package com.ridedispatch.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.GeoPoint;
import java.time.Duration;
import java.time.Instant;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RushHourTest {

    private final SimulatorProperties.RushHour settings = new SimulatorProperties.RushHour(0.4, 12.9716, 77.5946, 600,
            Duration.ofMinutes(2), Duration.ofMinutes(6));

    @Test
    void isActiveOnlyInsideItsWindowAfterTheRidersStart() {
        RushHour rush = new RushHour(settings);
        assertThat(rush.active()).as("riders not started").isFalse();
        assertThat(rush.activeAt(Duration.ofSeconds(119))).isFalse();
        assertThat(rush.activeAt(Duration.ofMinutes(2))).isTrue();
        assertThat(rush.activeAt(Duration.ofMinutes(6))).isFalse();
        rush.ridersStarted(Instant.now().minus(Duration.ofMinutes(3)));
        assertThat(rush.active()).isTrue();
        assertThat(new RushHour(new SimulatorProperties.RushHour(0, 12.9, 77.5, 600, Duration.ZERO, Duration.ofMinutes(5))).activeAt(
                Duration.ofMinutes(1))).as("share 0 = off").isFalse();
    }

    @Test
    void hotspotPickupsFallWithinTheRadiusAtTheConfiguredShare() {
        RushHour rush = new RushHour(settings);
        rush.ridersStarted(Instant.now().minus(Duration.ofMinutes(3)));
        Random random = new Random(1);
        int hits = 0;
        for (int i = 0; i < 10_000; i++) {
            GeoPoint p = rush.pickupOrNull(random);
            if (p != null) {
                hits++;
                assertThat(p.distanceMetersTo(rush.hotspot())).isLessThanOrEqualTo(601);
            }
        }
        assertThat(hits).isBetween(3_800, 4_200);
    }
}
