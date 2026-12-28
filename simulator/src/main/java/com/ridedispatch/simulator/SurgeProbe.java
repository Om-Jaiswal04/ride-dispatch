package com.ridedispatch.simulator;

import com.ridedispatch.common.domain.GeoPoint;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Every 15 s, quotes a ride from the hotspot and from a control point ~3.3 km away, and logs both multipliers: the surge
 * time series of a rush-hour run, and evidence that the surge is local.
 */
final class SurgeProbe implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(SurgeProbe.class);
    private static final long PERIOD_MS = 15_000;

    record Sample(long secondsSinceRidersStarted, boolean rushHour, double multiplier, double control) {
    }

    private final ApiClient api;
    private final SimulatorProperties properties;
    private final RushHour rushHour;
    private final List<Sample> samples = new ArrayList<>();
    private volatile ApiClient.Tokens tokens;
    private volatile boolean stopped;

    SurgeProbe(ApiClient api, ApiClient.Tokens tokens, SimulatorProperties properties, RushHour rushHour) {
        this.api = api;
        this.tokens = tokens;
        this.properties = properties;
        this.rushHour = rushHour;
    }

    @Override
    public void run() {
        GeoPoint from = rushHour.hotspot();
        GeoPoint to = GeoPoint.of(from.lat() + 0.018, from.lng());   // ~2 km north
        GeoPoint control = GeoPoint.of(from.lat() - 0.03, from.lng());   // ~3.3 km south
        GeoPoint controlTo = GeoPoint.of(control.lat() - 0.018 < properties.area().minLat() ? control.lat() + 0.018
                : control.lat() - 0.018, control.lng());
        while (!stopped) {
            try {
                if (tokens.accessExpiresAt().isBefore(java.time.Instant.now().plusSeconds(30))) {
                    tokens = Retry.withBackoff(properties.maxAttempts(), () -> api.refresh(tokens));
                }
                double multiplier = api.quote(tokens, from, to, "ECONOMY").surgeMultiplier();
                double controlMultiplier = api.quote(tokens, control, controlTo, "ECONOMY").surgeMultiplier();
                Duration since = rushHour.sinceRidersStarted();
                Sample sample = new Sample(since.toSeconds(), rushHour.activeAt(since), multiplier, controlMultiplier);
                synchronized (samples) {
                    samples.add(sample);
                }
                log.info("surge-probe t=+{}s rushHour={} hotspot={} control={}", sample.secondsSinceRidersStarted(), sample.rushHour(),
                        String.format(java.util.Locale.ROOT, "%.2f", multiplier), String.format(java.util.Locale.ROOT, "%.2f", controlMultiplier));
            } catch (RuntimeException e) {
                log.warn("surge-probe failed: {}", e.getMessage());
            }
            try {
                Thread.sleep(PERIOD_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    void stop() {
        stopped = true;
    }

    /** When surge first rose after the rush started, its peak, and when it was back to 1.00 after the rush ended. */
    String summary() {
        List<Sample> all = samples();
        long from = properties.rushHour().from().toSeconds();
        long until = properties.rushHour().until().toSeconds();
        Sample firstRise = all.stream().filter(s -> s.secondsSinceRidersStarted() >= from && s.multiplier() > 1.0).findFirst().orElse(null);
        double peak = all.stream().mapToDouble(Sample::multiplier).max().orElse(1.0);
        double controlPeak = all.stream().mapToDouble(Sample::control).max().orElse(1.0);
        double baselinePeak = all.stream().filter(s -> s.secondsSinceRidersStarted() < from).mapToDouble(Sample::multiplier).max()
                .orElse(1.0);
        Sample backToNormal = all.stream().filter(s -> s.secondsSinceRidersStarted() >= until && s.multiplier() <= 1.0).findFirst()
                .orElse(null);
        return String.format(java.util.Locale.ROOT, "surge-probe summary: %d samples; rush hour +%ds..+%ds; hotspot before rush max "
                        + "%.2f; first > 1.00 at %s; peak %.2f; back to 1.00 at %s; control point max %.2f", all.size(), from, until,
                baselinePeak, firstRise == null ? "never" : "+" + firstRise.secondsSinceRidersStarted() + "s",
                peak, backToNormal == null ? "not within the run" : "+" + backToNormal.secondsSinceRidersStarted() + "s", controlPeak);
    }

    List<Sample> samples() {
        synchronized (samples) {
            return List.copyOf(samples);
        }
    }
}
