package com.ridedispatch.simulator;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.simulator.*} — override on the command line, e.g.
 * {@code ./gradlew :simulator:bootRun --args='--rd.simulator.drivers=5000 --rd.simulator.duration=5m'}.
 *
 * @param duration       how long to run; {@code 0s} = until interrupted
 * @param goOfflineOnExit end shifts cleanly on exit; {@code false} simulates a crash (drivers must go stale)
 * @param seed           makes positions and movement reproducible
 * @param rampUp         drivers start evenly over this period; {@code 0s} = all at once (reconnect-storm test)
 * @param maxAttempts    attempts per API call on transient failures (backoff with full jitter)
 * @param riders         simulated riders (0 = drivers only)
 * @param riderMode      BURST: every rider requests once at the same moment; STEADY: requests repeat with random gaps
 * @param meanRequestGap STEADY: mean gap between one rider's rides (exponential)
 * @param rideHold       STEADY: an assigned ride is held this long, then cancelled (frees the driver until Phase 4)
 * @param riderWarmup    riders start this long after the drivers, so drivers are online and pinging
 * @param acceptProbability chance a driver accepts an offer (otherwise declines)
 * @param maxAcceptDelay drivers answer offers after a random delay up to this
 */
@ConfigurationProperties("rd.simulator")
record SimulatorProperties(
        @DefaultValue("http://localhost:8080") URI gatewayUrl,
        @DefaultValue("ws://localhost:8083/ws/driver") URI realtimeUrl,
        @DefaultValue("100") int drivers,
        @DefaultValue("0") int firstDriverIndex,
        @DefaultValue("4s") Duration pingInterval,
        @DefaultValue("2m") Duration duration,
        @DefaultValue("true") boolean goOfflineOnExit,
        @DefaultValue("32") int setupConcurrency,
        @DefaultValue("42") long seed,
        @DefaultValue("30s") Duration rampUp,
        @DefaultValue("8") int maxAttempts,
        @DefaultValue("0") int riders,
        @DefaultValue("BURST") RiderMode riderMode,
        @DefaultValue("60s") Duration meanRequestGap,
        @DefaultValue("20s") Duration rideHold,
        @DefaultValue("15s") Duration riderWarmup,
        @DefaultValue("0.9") double acceptProbability,
        @DefaultValue("3s") Duration maxAcceptDelay,
        @DefaultValue("simulator-password-123") String password,
        @DefaultValue Area area) {

    enum RiderMode { BURST, STEADY }

    /** Defaults: central Bengaluru, inside the configured service area. */
    record Area(
            @DefaultValue("12.88") double minLat,
            @DefaultValue("77.50") double minLng,
            @DefaultValue("13.08") double maxLat,
            @DefaultValue("77.72") double maxLng) {
    }
}
