package com.ridedispatch.simulator;

import com.ridedispatch.common.domain.GeoPoint;
import java.time.Duration;
import java.util.Random;
import java.util.UUID;

/**
 * A rider: requests a ride through the gateway and follows it to the end. Once a driver is assigned, it publishes the
 * start code it sees (the in-process stand-in for telling the driver at pickup) and, with a small probability,
 * cancels before pickup. BURST riders ride once; STEADY riders keep requesting with random gaps.
 */
final class SimulatedRider implements Runnable {

    private static final long FIRST_POLL_MS = 500;
    private static final long MAX_POLL_MS = 5_000;
    private static final Duration GIVE_UP = Duration.ofMinutes(30);
    private static final long MAX_CANCEL_DELAY_MS = Duration.ofMinutes(3).toMillis();

    private final RiderAccount account;
    private final ApiClient api;
    private final SimulatorProperties properties;
    private final Stats stats;
    private final StartCodes codes;
    private final RushHour rushHour;
    private final Random random;
    private volatile ApiClient.Tokens tokens;
    private volatile boolean stopRequesting;
    private volatile boolean stopped;

    SimulatedRider(RiderAccount account, ApiClient.Tokens tokens, ApiClient api, SimulatorProperties properties, Stats stats,
            StartCodes codes, RushHour rushHour) {
        this.account = account;
        this.tokens = tokens;
        this.api = api;
        this.properties = properties;
        this.stats = stats;
        this.codes = codes;
        this.rushHour = rushHour;
        this.random = new Random(Seeds.of(properties.seed(), Seeds.Stream.RIDER, account.index()));
    }

    @Override
    public void run() {
        do {
            if (properties.riderMode() == SimulatorProperties.RiderMode.STEADY) {
                sleep((long) (-Math.log(1 - random.nextDouble()) * properties.meanRequestGap().toMillis()));
            }
            if (stopRequesting || stopped) {
                return;
            }
            try {
                rideOnce();
            } catch (RuntimeException e) {
                stats.errors.incrementAndGet();
            }
        } while (properties.riderMode() == SimulatorProperties.RiderMode.STEADY && !stopRequesting && !stopped);
    }

    private void rideOnce() {
        refreshIfNeeded();
        GeoPoint hotspotPickup = rushHour.pickupOrNull(random);
        GeoPoint pickup = hotspotPickup != null ? hotspotPickup : randomPoint();
        GeoPoint dropoff;
        double distance;
        do {
            dropoff = randomPoint();
            distance = pickup.distanceMetersTo(dropoff);
        } while (distance < properties.minTripMeters() || distance > properties.maxTripMeters());
        GeoPoint to = dropoff;
        String vehicleType = DriverAccount.of(account.index()).vehicleType();   // same 70/20/10 mix as drivers
        // ONE key per ride, reused by every retry: if an attempt succeeded but its response was lost, the retry must
        // replay that ride — a fresh key would be a second request (409 RIDE_ALREADY_ACTIVE, or worse).
        String idempotencyKey = "sim-" + UUID.randomUUID();
        ApiClient.PricedQuote quote = Retry.withBackoff(properties.maxAttempts(), () -> api.quote(tokens, pickup, to, vehicleType));
        stats.quotes.incrementAndGet();
        if (quote.surgeMultiplier() > 1.0) {
            stats.surgedQuotes.incrementAndGet();
        }
        long started = System.nanoTime();
        String rideId = Retry.withBackoff(properties.maxAttempts(), () -> api.requestRide(tokens, idempotencyKey, quote.token()));
        stats.ridesRequested.incrementAndGet();
        stats.ridesInFlight.incrementAndGet();
        try {
            follow(rideId, started);
        } finally {
            stats.ridesInFlight.decrementAndGet();
            codes.forget(rideId);
        }
    }

    private void follow(String rideId, long started) {
        long deadline = System.nanoTime() + GIVE_UP.toNanos();
        long pollMs = FIRST_POLL_MS;
        String lastStatus = "SEARCHING";
        boolean assignedOnce = false;
        long cancelAt = Long.MAX_VALUE;   // nanoTime at which to cancel, if this rider decided to
        while (!stopped && System.nanoTime() < deadline) {
            sleep(pollMs);
            refreshIfNeeded();
            ApiClient.Ride ride = Retry.withBackoff(properties.maxAttempts(), () -> api.ride(tokens, rideId));
            if (ride == null) {
                throw new ApiClient.ApiException("get own ride", 404, rideId);
            }
            // Back off while nothing changes (polling at a fixed rate overloads servers); react quickly after a change.
            pollMs = ride.status().equals(lastStatus) ? Math.min(MAX_POLL_MS, (long) (pollMs * 1.5)) : FIRST_POLL_MS;
            lastStatus = ride.status();
            switch (ride.status()) {
                case "DRIVER_ASSIGNED", "DRIVER_ARRIVED" -> {
                    if (ride.startCode() != null) {
                        codes.publish(rideId, ride.startCode());   // a re-dispatched ride gets a new code
                    }
                    if (!assignedOnce) {
                        assignedOnce = true;
                        stats.ridesAssigned.incrementAndGet();
                        stats.assignMillis.add((System.nanoTime() - started) / 1_000_000);
                        if (random.nextDouble() < properties.riderCancelProbability()) {
                            cancelAt = System.nanoTime() + random.nextLong(MAX_CANCEL_DELAY_MS) * 1_000_000;
                        }
                    }
                    if (ride.status().equals("DRIVER_ASSIGNED") && System.nanoTime() >= cancelAt) {
                        int status = Retry.withBackoff(properties.maxAttempts(), () -> api.cancelRide(tokens, rideId, "changed plans"));
                        if (status == 200) {
                            stats.riderCancels.incrementAndGet();
                            stats.ridesCancelled.incrementAndGet();
                            return;
                        }
                    }
                }
                case "IN_PROGRESS" -> codes.forget(rideId);
                case "COMPLETED" -> {
                    stats.ridesCompleted.incrementAndGet();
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
                    // SEARCHING (again, if the driver handed the ride back)
                }
            }
        }
    }

    /** No new rides; the current one is followed to its end. */
    void stopRequesting() {
        stopRequesting = true;
    }

    /** Stop immediately, even mid-ride. */
    void stop() {
        stopRequesting = true;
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
