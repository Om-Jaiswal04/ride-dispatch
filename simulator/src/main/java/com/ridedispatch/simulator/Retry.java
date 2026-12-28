package com.ridedispatch.simulator;

import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Retries idempotent API calls on transient failures with exponential backoff and full jitter — what a real mobile
 * client must do, otherwise thousands of clients retrying in lockstep keep a recovering system down.
 */
final class Retry {

    private static final Set<Integer> TRANSIENT = Set.of(-1, 429, 500, 502, 503, 504);

    private Retry() {
    }

    static <T> T withBackoff(int maxAttempts, Supplier<T> call) {
        long capMs = 500;
        for (int attempt = 1; ; attempt++) {
            try {
                return call.get();
            } catch (ApiClient.ApiException e) {
                if (attempt >= maxAttempts || !TRANSIENT.contains(e.status)) {
                    throw e;
                }
                sleep(ThreadLocalRandom.current().nextLong(capMs + 1));   // full jitter
                capMs = Math.min(capMs * 2, 10_000);
            }
        }
    }

    static void withBackoff(int maxAttempts, Runnable call) {
        withBackoff(maxAttempts, () -> {
            call.run();
            return null;
        });
    }

    static boolean isTransient(int status) {
        return TRANSIENT.contains(status);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }
}
