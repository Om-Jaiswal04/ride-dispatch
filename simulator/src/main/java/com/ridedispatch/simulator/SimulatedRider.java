package com.ridedispatch.simulator;

import com.ridedispatch.common.domain.GeoPoint;
import java.time.Duration;
import java.util.Random;
import java.util.UUID;

/** A rider: requests rides through the gateway and watches them until a driver is assigned (or none is found). */
final class SimulatedRider implements Runnable {

    private static final long FIRST_POLL_MS = 500;
    private static final long MAX_POLL_MS = 5_000;
    private static final Duration GIVE_UP = Duration.ofMinutes(4);

    private final RiderAccount account;
    private final ApiClient api;
    private final SimulatorProperties properties;
    private final Stats stats;
    private final Random random;
    private volatile ApiClient.Tokens tokens;
    private volatile boolean stopped;

    SimulatedRider(RiderAccount account, ApiClient.Tokens tokens, ApiClient api, SimulatorProperties properties, Stats stats) {
        this.account = account;
        this.tokens = tokens;
        this.api = api;
        this.properties = properties;
        this.stats = stats;
        this.random = new Random(properties.seed() * 7_919 + account.index());
    }

    @Override
    public void run() {
        do {
            if (properties.riderMode() == SimulatorProperties.RiderMode.STEADY) {
                sleep((long) (-Math.log(1 - random.nextDouble()) * properties.meanRequestGap().toMillis()));
            }
            if (stopped) {
                return;
            }
            try {
                rideOnce();
            } catch (RuntimeException e) {
                stats.errors.incrementAndGet();
            }
        } while (properties.riderMode() == SimulatorProperties.RiderMode.STEADY && !stopped);
    }

    private void rideOnce() {
        refreshIfNeeded();
        GeoPoint pickup = randomPoint();
        GeoPoint dropoff;
        do {
            dropoff = randomPoint();
        } while (pickup.distanceMetersTo(dropoff) < 500);
        GeoPoint to = dropoff;
        String vehicleType = DriverAccount.of(account.index()).vehicleType();   // same 70/20/10 mix as drivers
        // ONE key per ride, reused by every retry: if an attempt succeeded but its response was lost, the retry must
        // replay that ride — a fresh key would be a second request (409 RIDE_ALREADY_ACTIVE, or worse).
        String idempotencyKey = "sim-" + UUID.randomUUID();
        long started = System.nanoTime();
        String rideId = Retry.withBackoff(properties.maxAttempts(),
                () -> api.requestRide(tokens, idempotencyKey, pickup, to, vehicleType));
        stats.ridesRequested.incrementAndGet();
        long deadline = System.nanoTime() + GIVE_UP.toNanos();
        long pollMs = FIRST_POLL_MS;
        while (!stopped && System.nanoTime() < deadline) {
            sleep(pollMs);
            pollMs = Math.min(MAX_POLL_MS, (long) (pollMs * 1.5));   // back off: polling at a fixed rate overloads servers
            refreshIfNeeded();
            String status = Retry.withBackoff(properties.maxAttempts(), () -> api.rideStatus(tokens, rideId));
            switch (status) {
                case "DRIVER_ASSIGNED" -> {
                    stats.ridesAssigned.incrementAndGet();
                    stats.assignMillis.add((System.nanoTime() - started) / 1_000_000);
                    if (properties.riderMode() == SimulatorProperties.RiderMode.STEADY) {
                        sleep(properties.rideHold().toMillis());
                        refreshIfNeeded();
                        Retry.withBackoff(properties.maxAttempts(), () -> api.cancelRide(tokens, rideId));
                        stats.ridesCancelled.incrementAndGet();
                    }
                    return;
                }
                case "NO_DRIVER_FOUND" -> {
                    stats.ridesNoDriver.incrementAndGet();
                    return;
                }
                case "CANCELLED" -> {
                    stats.ridesCancelled.incrementAndGet();
                    return;
                }
                default -> {
                    // still SEARCHING
                }
            }
        }
    }

    void stop() {
        stopped = true;
    }

    private void refreshIfNeeded() {
        if (tokens.accessExpiresAt().isBefore(java.time.Instant.now().plusSeconds(30))) {
            tokens = Retry.withBackoff(properties.maxAttempts(), () -> api.refresh(tokens));
        }
    }

    private GeoPoint randomPoint() {
        SimulatorProperties.Area a = properties.area();
        return GeoPoint.of(a.minLat() + random.nextDouble() * (a.maxLat() - a.minLat()),
                a.minLng() + random.nextDouble() * (a.maxLng() - a.minLng()));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(Math.max(0, millis));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
