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
 * @param tripSpeedMps   driving speed to the pickup and the drop-off
 * @param minTripMeters  riders pick a drop-off at least this far (straight line) from the pickup
 * @param maxTripMeters  ...and at most this far, so trips finish within a run
 * @param riderCancelProbability chance a rider cancels an assigned ride before pickup (at a random moment in the
 *                       first 3 minutes, so both free and fee cancellations happen)
 * @param driverCancelProbability chance a driver hands an assigned ride back before arriving (re-dispatch)
 * @param wrongCodeProbability chance a driver first types a wrong start code
 * @param drainTimeout   at the end, riders stop requesting and in-flight rides get this long to finish
 * @param rushHour       a demand hotspot (surge demo): during [from, until) after the riders start, {@code share} of
 *                       ride requests are picked up within {@code radiusMeters} of the hotspot; a probe quotes there
 *                       every 15 s and logs the multiplier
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
        @DefaultValue("12") double tripSpeedMps,
        @DefaultValue("1000") double minTripMeters,
        @DefaultValue("4000") double maxTripMeters,
        @DefaultValue("0.05") double riderCancelProbability,
        @DefaultValue("0.03") double driverCancelProbability,
        @DefaultValue("0.05") double wrongCodeProbability,
        @DefaultValue("3m") Duration drainTimeout,
        @DefaultValue RushHour rushHour,
        @DefaultValue("15s") Duration riderWarmup,
        @DefaultValue("0.9") double acceptProbability,
        @DefaultValue("3s") Duration maxAcceptDelay,
        @DefaultValue("simulator-password-123") String password,
        @DefaultValue Area area) {

    enum RiderMode { BURST, STEADY }

    SimulatorProperties {
        if (minTripMeters < 0 || minTripMeters > maxTripMeters) {
            throw new IllegalArgumentException("need 0 <= min-trip-meters <= max-trip-meters");
        }
        if (tripSpeedMps <= 0 || tripSpeedMps > 60) {
            throw new IllegalArgumentException("trip-speed-mps must be within (0, 60]");
        }
    }

    record RushHour(
            @DefaultValue("0") double share,
            @DefaultValue("12.9716") double lat,
            @DefaultValue("77.5946") double lng,
            @DefaultValue("600") double radiusMeters,
            @DefaultValue("0s") Duration from,
            @DefaultValue("0s") Duration until) {

        boolean enabled() {
            return share > 0 && until.compareTo(from) > 0;
        }
    }

    /** Defaults: central Bengaluru, inside the configured service area. */
    record Area(
            @DefaultValue("12.88") double minLat,
            @DefaultValue("77.50") double minLng,
            @DefaultValue("13.08") double maxLat,
            @DefaultValue("77.72") double maxLng) {
    }
}
