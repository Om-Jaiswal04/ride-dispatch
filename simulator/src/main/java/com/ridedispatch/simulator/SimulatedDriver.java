package com.ridedispatch.simulator;

import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import com.ridedispatch.common.domain.GeoPoint;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One driver: goes online over REST, then streams pings over the WebSocket until stopped. Reconnects with backoff;
 * on close 4001 (access token expired) it refreshes its tokens first.
 *
 * <p>Offers are answered like a person would (after a moment, usually accepting). An assigned ride is driven end to
 * end: steer to the pickup, mark arrived, start with the rider's code, steer to the drop-off, complete. Pushed
 * {@code TRIP_UPDATE}s abort a ride the rider cancelled at once; a status poll every few seconds covers a lost push.
 */
final class SimulatedDriver implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(SimulatedDriver.class);
    private static final int TOKEN_EXPIRED = 4001;
    private static final double ARRIVED_WITHIN_METERS = 30;
    private static final Duration ASSIGNMENT_WAIT = Duration.ofSeconds(20);
    private static final Duration CODE_WAIT = Duration.ofSeconds(90);
    private static final Duration LEG_LIMIT = Duration.ofMinutes(20);
    private static final long STATUS_CHECK_MS = 5_000;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The ride this driver is on. {@code cancelled} is set by a pushed TRIP_UPDATE. */
    private static final class Trip {
        final String id;
        volatile boolean cancelled;

        Trip(String id) {
            this.id = id;
        }
    }

    private final DriverAccount account;
    private final ApiClient api;
    private final HttpClient wsClient;
    private final SimulatorProperties properties;
    private final Stats stats;
    private final RandomWalk walk;
    private final Random jitter;
    private final StartCodes codes;
    private final AtomicReference<Trip> trip = new AtomicReference<>();
    private volatile boolean stopped;
    private volatile boolean online;
    private volatile ApiClient.Tokens tokens;
    private volatile WebSocket socket;

    SimulatedDriver(DriverAccount account, ApiClient.Tokens tokens, ApiClient api, HttpClient wsClient,
            SimulatorProperties properties, Stats stats, StartCodes codes) {
        this.codes = codes;
        this.account = account;
        this.tokens = tokens;
        this.api = api;
        this.wsClient = wsClient;
        this.properties = properties;
        this.stats = stats;
        this.walk = new RandomWalk(Seeds.of(properties.seed(), Seeds.Stream.DRIVER_WALK, account.index()), properties.area());
        this.jitter = new Random(Seeds.of(properties.seed(), Seeds.Stream.DRIVER_JITTER, account.index()));
    }

    @Override
    public void run() {
        try {
            Retry.withBackoff(properties.maxAttempts(), () -> api.goOnline(tokens, walk.position()));
            online = true;
            stats.online.incrementAndGet();
        } catch (RuntimeException e) {
            stats.errors.incrementAndGet();
            log.warn("Driver {} could not go online: {}", account.index(), e.getMessage());
            return;
        }
        long backoffMs = 500;
        while (!stopped) {
            CompletableFuture<Integer> closed = new CompletableFuture<>();
            try {
                refreshIfExpiringSoon();
                socket = wsClient.newWebSocketBuilder()
                        .header("Authorization", "Bearer " + tokens.accessToken())
                        .connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(properties.realtimeUrl(), new DriverListener(closed, this::onServerMessage))
                        .get(15, TimeUnit.SECONDS);
                stats.connected.incrementAndGet();
                backoffMs = 500;
                try {
                    streamUntilClosed(closed);
                } finally {
                    stats.connected.decrementAndGet();
                }
                Integer code = closed.getNow(null);
                if (code != null && code == TOKEN_EXPIRED) {
                    tokens = Retry.withBackoff(properties.maxAttempts(), () -> api.refresh(tokens));
                    stats.tokenRefreshes.incrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                if (stopped) {
                    return;
                }
                stats.errors.incrementAndGet();
                log.debug("Driver {} connection problem: {}", account.index(), e.toString());
                sleepQuietly(backoffMs);
                backoffMs = Math.min(backoffMs * 2, 10_000);
            }
            if (!stopped) {
                stats.reconnects.incrementAndGet();
            }
        }
    }

    private void streamUntilClosed(CompletableFuture<Integer> closed) throws InterruptedException {
        // Spread connections' pings over the interval instead of sending in lockstep.
        Thread.sleep(jitter.nextLong(properties.pingInterval().toMillis()));
        while (!stopped && !closed.isDone()) {
            double seconds = properties.pingInterval().toMillis() / 1000.0;
            walk.step(seconds);
            String message = String.format(Locale.ROOT,
                    "{\"type\":\"LOC\",\"lat\":%.6f,\"lng\":%.6f,\"heading\":%.1f,\"speed\":%.1f,\"ts\":%d}",
                    walk.position().lat(), walk.position().lng(), RandomWalk.wireHeading(walk.heading()), walk.speed(),
                    Instant.now().toEpochMilli());
            try {
                socket.sendText(message, true).get(5, TimeUnit.SECONDS);
                stats.pingsSent.incrementAndGet();
            } catch (Exception e) {
                return;   // connection broken: the outer loop reconnects
            }
            long jitterMs = jitter.nextLong(-200, 201);
            Thread.sleep(Math.max(1_000, properties.pingInterval().toMillis() + jitterMs));
        }
    }

    private void refreshIfExpiringSoon() {
        if (tokens.accessExpiresAt().isBefore(Instant.now().plusSeconds(30))) {
            tokens = Retry.withBackoff(properties.maxAttempts(), () -> api.refresh(tokens));
            stats.tokenRefreshes.incrementAndGet();
        }
    }

    /** Stops streaming; optionally ends the shift cleanly. */
    void stop(boolean goOffline) {
        stopped = true;
        WebSocket current = socket;
        if (current != null) {
            current.abort();
        }
        if (!online) {
            return;
        }
        if (goOffline) {
            try {
                refreshIfExpiringSoon();
                Retry.withBackoff(properties.maxAttempts(), () -> api.goOffline(tokens));
            } catch (ApiClient.ApiException e) {
                if (e.status == 409) {
                    stats.offlineRefusedOnTrip.incrementAndGet();   // mid-ride: the platform keeps the trip, correctly
                } else {
                    stats.errors.incrementAndGet();
                }
            } catch (RuntimeException e) {
                stats.errors.incrementAndGet();
            }
        }
        stats.online.decrementAndGet();
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Pushed messages: OFFERs are answered on a virtual thread; a TRIP_UPDATE can cancel the current ride. */
    private void onServerMessage(String text) {
        JsonNode message;
        try {
            message = JSON.readTree(text);
        } catch (RuntimeException e) {
            return;
        }
        switch (message.path("type").asString("")) {
            case "OFFER" -> {
                String offerId = message.path("offerId").asString("");
                String tripId = message.path("tripId").asString("");
                if (!offerId.isEmpty() && !tripId.isEmpty()) {
                    stats.offersReceived.incrementAndGet();
                    Thread.ofVirtual().start(() -> answerOffer(offerId, tripId));
                }
            }
            case "TRIP_UPDATE" -> {
                Trip current = trip.get();
                if (current != null && current.id.equals(message.path("tripId").asString())
                        && message.path("status").asString().equals("CANCELLED")) {
                    current.cancelled = true;
                }
            }
            default -> {
                // PONG, OFFER_CLOSED, ...
            }
        }
    }

    private void answerOffer(String offerId, String tripId) {
        sleepQuietly(jitter.nextLong(Math.max(1, properties.maxAcceptDelay().toMillis())));
        try {
            if (trip.get() != null || jitter.nextDouble() >= properties.acceptProbability()) {
                api.declineOffer(tokens, offerId);
                stats.offersDeclined.incrementAndGet();
                return;
            }
            int status = Retry.withBackoff(properties.maxAttempts(), () -> transientAsException(api.acceptOffer(tokens, offerId)));
            if (status == 200 || status == 202) {
                stats.offersAccepted.incrementAndGet();
                drive(tripId);
            } else {
                stats.acceptsTooLate.incrementAndGet();
            }
        } catch (RuntimeException e) {
            stats.errors.incrementAndGet();
        }
    }

    /** Drives one assigned ride to its end (or until it is cancelled or the simulator stops). */
    private void drive(String tripId) {
        Trip current = new Trip(tripId);
        if (!trip.compareAndSet(null, current)) {
            return;
        }
        stats.tripsInProgress.incrementAndGet();
        try {
            ApiClient.Ride ride = awaitAssignment(tripId);
            if (ride == null) {
                return;   // the accept did not turn into an assignment (202 that trip-service later refused)
            }
            if (jitter.nextDouble() < properties.driverCancelProbability()) {
                sleepQuietly(2_000 + jitter.nextLong(8_000));
                if (cancel(tripId, "vehicle problem") == 200) {
                    stats.driverCancels.incrementAndGet();
                }
                return;
            }
            if (!driveTo(current, ride.pickup()) || call(() -> api.markArrived(tokens, tripId)) != 200) {
                stats.tripsAbandoned.incrementAndGet();
                return;
            }
            String code = awaitStartCode(current);
            if (code == null) {
                if (!current.cancelled && !stopped && cancel(tripId, "rider did not show up") == 200) {
                    stats.noShows.incrementAndGet();
                } else {
                    stats.tripsAbandoned.incrementAndGet();
                }
                return;
            }
            if (jitter.nextDouble() < properties.wrongCodeProbability()
                    && call(() -> api.startRide(tokens, tripId, wrongCode(code))) == 422) {
                stats.wrongCodes.incrementAndGet();
            }
            if (call(() -> api.startRide(tokens, tripId, code)) != 200
                    || !driveTo(current, ride.dropoff())
                    || call(() -> api.completeRide(tokens, tripId, walk.position())) != 200) {
                stats.tripsAbandoned.incrementAndGet();
                return;
            }
            stats.tripsCompleted.incrementAndGet();
        } catch (RuntimeException e) {
            stats.errors.incrementAndGet();
            log.debug("Driver {} trip {} failed: {}", account.index(), tripId, e.toString());
        } finally {
            walk.steerTowards(null, 0);
            trip.set(null);
            stats.tripsInProgress.decrementAndGet();
        }
    }

    /** After a 200 the ride is already ours; after a 202 trip-service may still refuse, so poll briefly. */
    private ApiClient.@Nullable Ride awaitAssignment(String tripId) {
        long deadline = System.nanoTime() + ASSIGNMENT_WAIT.toNanos();
        while (!stopped && System.nanoTime() < deadline) {
            ApiClient.Ride ride = Retry.withBackoff(properties.maxAttempts(), () -> api.ride(tokens, tripId));
            if (ride != null && ride.status().equals("DRIVER_ASSIGNED")) {
                return ride;
            }
            if (ride != null && !ride.status().equals("SEARCHING")) {
                return null;   // visible to us but already past assignment (cancelled meanwhile)
            }
            sleepQuietly(1_000);
        }
        return null;
    }

    /** Steers to {@code target}; false if the ride was cancelled, the simulator stopped or the leg took too long. */
    private boolean driveTo(Trip current, GeoPoint target) {
        walk.steerTowards(target, properties.tripSpeedMps());
        long deadline = System.nanoTime() + LEG_LIMIT.toNanos();
        long nextCheck = System.nanoTime() + STATUS_CHECK_MS * 1_000_000;
        while (!stopped && !current.cancelled && System.nanoTime() < deadline) {
            if (walk.position().distanceMetersTo(target) <= ARRIVED_WITHIN_METERS) {
                return true;
            }
            if (System.nanoTime() >= nextCheck) {
                nextCheck = System.nanoTime() + STATUS_CHECK_MS * 1_000_000;
                if (rideEnded(current.id)) {
                    return false;
                }
            }
            sleepQuietly(500);
        }
        return false;
    }

    /** Waits for the rider to "tell" the code (see {@link StartCodes}). */
    private @Nullable String awaitStartCode(Trip current) {
        long deadline = System.nanoTime() + CODE_WAIT.toNanos();
        long nextCheck = System.nanoTime() + STATUS_CHECK_MS * 1_000_000;
        while (!stopped && !current.cancelled && System.nanoTime() < deadline) {
            java.util.Optional<String> code = codes.lookup(current.id);
            if (code.isPresent()) {
                return code.get();
            }
            if (System.nanoTime() >= nextCheck) {
                nextCheck = System.nanoTime() + STATUS_CHECK_MS * 1_000_000;
                if (rideEnded(current.id)) {
                    return null;
                }
            }
            sleepQuietly(500);
        }
        return null;
    }

    /** Covers a lost TRIP_UPDATE push. */
    private boolean rideEnded(String tripId) {
        ApiClient.Ride ride = Retry.withBackoff(properties.maxAttempts(), () -> api.ride(tokens, tripId));
        return ride == null || ride.status().equals("CANCELLED") || ride.status().equals("COMPLETED");
    }

    private int cancel(String tripId, String reason) {
        return call(() -> api.cancelRide(tokens, tripId, reason));
    }

    private int call(java.util.function.Supplier<Integer> request) {
        refreshIfExpiringSoon();
        return Retry.withBackoff(properties.maxAttempts(), request);
    }

    static String wrongCode(String code) {
        return String.format(Locale.ROOT, "%04d", (Integer.parseInt(code) + 1 + 4_999) % 10_000);
    }

    private static int transientAsException(int status) {
        if (Retry.isTransient(status)) {
            throw new ApiClient.ApiException("offer answer", status, "");
        }
        return status;
    }

    private static final class DriverListener implements WebSocket.Listener {

        private final CompletableFuture<Integer> closed;
        private final java.util.function.Consumer<String> onMessage;
        private final StringBuilder partial = new StringBuilder();

        DriverListener(CompletableFuture<Integer> closed, java.util.function.Consumer<String> onMessage) {
            this.closed = closed;
            this.onMessage = onMessage;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(Long.MAX_VALUE);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                String message = partial.toString();
                partial.setLength(0);
                onMessage.accept(message);
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.complete(-1);
        }
    }
}
