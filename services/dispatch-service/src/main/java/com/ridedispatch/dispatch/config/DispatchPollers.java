package com.ridedispatch.dispatch.config;

import com.ridedispatch.dispatch.application.DispatchProperties;
import com.ridedispatch.dispatch.application.DispatchService;
import com.ridedispatch.dispatch.application.SessionStore;
import com.ridedispatch.driverstate.DriverStateRedis;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Drives sessions forward: the due-queue poller runs session steps; the expiry poller resolves offers whose deadline
 * passed. Work runs on virtual threads with bounded concurrency (ADR-0015); every instance polls, and correctness under
 * concurrency comes from claim leases, session locks and the atomic driver-state scripts.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "rd.dispatch.pollers.enabled", havingValue = "true", matchIfMissing = true)
class DispatchPollers implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DispatchPollers.class);
    private static final int BATCH = 50;
    /** Bound per tick so one city's backlog cannot starve the others. */
    private static final int MAX_ROUNDS_PER_TICK = 100;

    private final DispatchService dispatch;
    private final SessionStore sessions;
    private final DriverStateRedis drivers;
    private final DispatchProperties properties;
    private final Clock clock;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore inFlight = new Semaphore(64);

    DispatchPollers(DispatchService dispatch, SessionStore sessions, DriverStateRedis drivers, DispatchProperties properties, Clock clock) {
        this.dispatch = dispatch;
        this.sessions = sessions;
        this.drivers = drivers;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Drains everything due, batch by batch, instead of one batch per tick (a fixed batch per tick capped throughput at
     * 250 sessions/s and added ~4 s to p99 time-to-first-offer in a 1,000-trip burst). Concurrency stays bounded:
     * {@link #submit} blocks while 64 steps are in flight, which is the backpressure.
     */
    @Scheduled(fixedDelayString = "${rd.dispatch.pollers.due-interval:200ms}")
    void pollDueSessions() {
        for (String city : properties.cities()) {
            List<UUID> claimed;
            int rounds = 0;
            do {
                claimed = sessions.claimDue(city, clock.instant(), properties.claimLease(), BATCH);
                for (UUID tripId : claimed) {
                    submit(() -> dispatch.advance(city, tripId), "advance " + tripId);
                }
            } while (claimed.size() == BATCH && ++rounds < MAX_ROUNDS_PER_TICK);
        }
    }

    @Scheduled(fixedDelayString = "${rd.dispatch.pollers.expiry-interval:250ms}")
    void pollExpiredOffers() {
        for (String city : properties.cities()) {
            // Expiry entries are removed by the scripts as they are processed, so re-reading returns the next ones;
            // a round only repeats when the previous one was full.
            List<DriverStateRedis.DueOffer> due;
            int rounds = 0;
            do {
                due = drivers.dueOffers(city, clock.instant(), BATCH);
                java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(due.size());
                for (DriverStateRedis.DueOffer offer : due) {
                    submit(() -> {
                        try {
                            dispatch.onOfferDue(city, offer);
                        } finally {
                            done.countDown();
                        }
                    }, "expire " + offer.offerId());
                }
                awaitQuietly(done);   // let this round finish so the next read does not return the same entries
            } while (due.size() == BATCH && ++rounds < MAX_ROUNDS_PER_TICK);
        }
    }

    private static void awaitQuietly(java.util.concurrent.CountDownLatch latch) {
        try {
            latch.await(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void submit(Runnable task, String description) {
        inFlight.acquireUninterruptibly();
        workers.submit(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                // The claim lease brings the session back; log and move on.
                log.warn("Dispatch step failed ({}): {}", description, e.toString());
            } finally {
                inFlight.release();
            }
        });
    }

    @Override
    public void destroy() {
        workers.shutdownNow();
    }
}
