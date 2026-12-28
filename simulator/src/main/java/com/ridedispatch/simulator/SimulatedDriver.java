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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One driver: goes online over REST, then streams pings over the WebSocket until stopped. Reconnects with backoff;
 * on close 4001 (access token expired) it refreshes its tokens first.
 */
final class SimulatedDriver implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(SimulatedDriver.class);
    private static final int TOKEN_EXPIRED = 4001;

    private final DriverAccount account;
    private final ApiClient api;
    private final HttpClient wsClient;
    private final SimulatorProperties properties;
    private final Stats stats;
    private final RandomWalk walk;
    private final Random jitter;
    private volatile boolean stopped;
    private volatile boolean online;
    private volatile ApiClient.Tokens tokens;
    private volatile WebSocket socket;

    SimulatedDriver(DriverAccount account, ApiClient.Tokens tokens, ApiClient api, HttpClient wsClient,
            SimulatorProperties properties, Stats stats) {
        this.account = account;
        this.tokens = tokens;
        this.api = api;
        this.wsClient = wsClient;
        this.properties = properties;
        this.stats = stats;
        this.walk = new RandomWalk(properties.seed() * 1_000_003 + account.index(), properties.area());
        this.jitter = new Random(properties.seed() + account.index());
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
                        .buildAsync(properties.realtimeUrl(), new CloseListener(closed))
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

    private record CloseListener(CompletableFuture<Integer> closed) implements WebSocket.Listener {

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(Long.MAX_VALUE);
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
