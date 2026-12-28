package com.ridedispatch.simulator;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** Runs N simulated drivers (one virtual thread each) for the configured duration. */
@SpringBootApplication
@EnableConfigurationProperties(SimulatorProperties.class)
public class SimulatorApplication implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(SimulatorApplication.class);

    private final SimulatorProperties properties;

    SimulatorApplication(SimulatorProperties properties) {
        this.properties = properties;
    }

    public static void main(String[] args) {
        SpringApplication.run(SimulatorApplication.class, args);
    }

    @Override
    public void run(String... args) throws Exception {
        ApiClient api = new ApiClient(properties.gatewayUrl());
        HttpClient wsClient = HttpClient.newHttpClient();
        Stats stats = new Stats();
        StartCodes codes = new StartCodes();
        RushHour rushHour = new RushHour(properties.rushHour());
        log.info("Simulating {} drivers against {} / {} for {}", properties.drivers(), properties.gatewayUrl(),
                properties.realtimeUrl(), properties.duration().isZero() ? "ever" : properties.duration());

        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<SimulatedDriver> drivers = setUp(api, wsClient, stats, codes, threads);
            long rampMs = properties.rampUp().toMillis();
            for (int i = 0; i < drivers.size(); i++) {
                SimulatedDriver driver = drivers.get(i);
                long startDelay = drivers.size() <= 1 ? 0 : rampMs * i / drivers.size();
                threads.submit(() -> {
                    try {
                        Thread.sleep(startDelay);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    driver.run();
                });
            }
            log.info("Starting drivers over {}", properties.rampUp());

            List<SimulatedRider> riders = setUpRiders(api, stats, codes, rushHour, threads);
            SurgeProbe probe = properties.rushHour().enabled() && !riders.isEmpty() ? setUpProbe(api, rushHour) : null;
            if (!riders.isEmpty()) {
                threads.submit(() -> {
                    try {
                        Thread.sleep(properties.rampUp().plus(properties.riderWarmup()).toMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    log.info("Starting {} riders ({})", riders.size(), properties.riderMode());
                    rushHour.ridersStarted(Instant.now());
                    if (probe != null) {
                        log.info("Rush hour: {} of requests at the hotspot from +{} to +{}", properties.rushHour().share(),
                                properties.rushHour().from(), properties.rushHour().until());
                        threads.submit(probe);
                    }
                    riders.forEach(threads::submit);
                });
            }

            Instant end = properties.duration().isZero() ? Instant.MAX : Instant.now().plus(properties.duration());
            while (Instant.now().isBefore(end)) {
                Thread.sleep(Math.min(10_000, Math.max(1, Duration.between(Instant.now(), end).toMillis())));
                log.info("stats: {}", stats.line());
            }

            riders.forEach(SimulatedRider::stopRequesting);
            Instant drainEnd = Instant.now().plus(properties.drainTimeout());
            if (stats.ridesInFlight.get() > 0) {
                log.info("Draining: no new rides; waiting up to {} for {} rides in flight", properties.drainTimeout(),
                        stats.ridesInFlight.get());
            }
            while (stats.ridesInFlight.get() > 0 && Instant.now().isBefore(drainEnd)) {
                Thread.sleep(2_000);
                if (Instant.now().getEpochSecond() % 10 < 2) {
                    log.info("stats: {}", stats.line());
                }
            }
            riders.forEach(SimulatedRider::stop);
            if (probe != null) {
                probe.stop();
            }
            log.info("Stopping ({})", properties.goOfflineOnExit() ? "drivers go offline" : "abrupt: drivers just disappear");
            Semaphore permits = new Semaphore(properties.setupConcurrency());
            List<Future<?>> stops = new ArrayList<>();
            for (SimulatedDriver driver : drivers) {
                stops.add(threads.submit(() -> {
                    permits.acquireUninterruptibly();
                    try {
                        driver.stop(properties.goOfflineOnExit());
                    } finally {
                        permits.release();
                    }
                }));
            }
            for (Future<?> stop : stops) {
                stop.get();
            }
            log.info("final stats: {}", stats.line());
            log.info("{}", stats.assignLatency());
            if (probe != null) {
                log.info("{}", probe.summary());
            }
            threads.shutdownNow();
        }
    }

    /** The probe uses its own rider account (index after the simulated riders). */
    private SurgeProbe setUpProbe(ApiClient api, RushHour rushHour) {
        RiderAccount account = RiderAccount.of(properties.riders());
        Retry.withBackoff(properties.maxAttempts(), () -> api.ensureRiderAccount(account, properties.password()));
        ApiClient.Tokens tokens = Retry.withBackoff(properties.maxAttempts(), () -> api.login(account.email(), properties.password()));
        return new SurgeProbe(api, tokens, properties, rushHour);
    }

    private List<SimulatedRider> setUpRiders(ApiClient api, Stats stats, StartCodes codes, RushHour rushHour, ExecutorService threads)
            throws Exception {
        Semaphore permits = new Semaphore(properties.setupConcurrency());
        List<Future<SimulatedRider>> futures = new ArrayList<>();
        for (int i = 0; i < properties.riders(); i++) {
            RiderAccount account = RiderAccount.of(i);
            futures.add(threads.submit(() -> {
                permits.acquire();
                try {
                    Retry.withBackoff(properties.maxAttempts(), () -> api.ensureRiderAccount(account, properties.password()));
                    ApiClient.Tokens tokens = Retry.withBackoff(properties.maxAttempts(), () -> api.login(account.email(), properties.password()));
                    return new SimulatedRider(account, tokens, api, properties, stats, codes, rushHour);
                } finally {
                    permits.release();
                }
            }));
        }
        List<SimulatedRider> riders = new ArrayList<>();
        for (Future<SimulatedRider> future : futures) {
            try {
                riders.add(future.get());
            } catch (Exception e) {
                stats.errors.incrementAndGet();
                log.warn("Rider setup failed: {}", e.getMessage());
            }
        }
        if (!riders.isEmpty()) {
            log.info("Set up {} riders", riders.size());
        }
        return riders;
    }

    /** Sign up (if needed) and log in every driver, with bounded concurrency (bcrypt is deliberately slow). */
    private List<SimulatedDriver> setUp(ApiClient api, HttpClient wsClient, Stats stats, StartCodes codes, ExecutorService threads)
            throws Exception {
        Instant started = Instant.now();
        Semaphore permits = new Semaphore(properties.setupConcurrency());
        List<Future<SimulatedDriver>> futures = new ArrayList<>();
        for (int i = 0; i < properties.drivers(); i++) {
            DriverAccount account = DriverAccount.of(properties.firstDriverIndex() + i);
            futures.add(threads.submit(() -> {
                permits.acquire();
                try {
                    Retry.withBackoff(properties.maxAttempts(), () -> api.ensureDriverAccount(account, properties.password()));
                    ApiClient.Tokens tokens = Retry.withBackoff(properties.maxAttempts(), () -> api.login(account, properties.password()));
                    return new SimulatedDriver(account, tokens, api, wsClient, properties, stats, codes);
                } finally {
                    permits.release();
                }
            }));
        }
        List<SimulatedDriver> drivers = new ArrayList<>();
        for (Future<SimulatedDriver> future : futures) {
            try {
                drivers.add(future.get());
            } catch (Exception e) {
                stats.errors.incrementAndGet();
                log.warn("Driver setup failed: {}", e.getMessage());
            }
        }
        log.info("Set up {} drivers in {} s", drivers.size(), Duration.between(started, Instant.now()).toSeconds());
        return drivers;
    }
}
