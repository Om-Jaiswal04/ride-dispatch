package com.ridedispatch.trip.config;

import com.ridedispatch.trip.application.TripRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code trips.searching.stuck}: trips still SEARCHING 150 s after the request — past dispatch's 2-minute deadline plus
 * grace, so something is wrong (dispatch down, events lost). Refreshed every 15 s by one indexed count, not per scrape.
 * The reconciler closes them after 3 minutes; the alert fires first.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class TripHealthGauges {

    static final Duration STUCK_AFTER = Duration.ofSeconds(150);
    private static final Logger log = LoggerFactory.getLogger(TripHealthGauges.class);

    private final TripRepository trips;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final AtomicLong stuck = new AtomicLong();

    TripHealthGauges(TripRepository trips, Clock clock, PlatformTransactionManager transactions, MeterRegistry meters) {
        this.trips = trips;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setReadOnly(true);
        Gauge.builder("trips.searching.stuck", stuck, AtomicLong::get)
                .description("Trips still SEARCHING 150 s after the request").register(meters);
    }

    @Scheduled(fixedDelayString = "PT15S", initialDelayString = "PT15S")
    void refresh() {
        try {
            Long count = tx.execute(s -> trips.countSearchingRequestedBefore(clock.instant().minus(STUCK_AFTER)));
            stuck.set(count == null ? 0 : count);
        } catch (RuntimeException e) {
            log.debug("Could not refresh trips.searching.stuck: {}", e.toString());
        }
    }
}
