package com.ridedispatch.trip.config;

import com.ridedispatch.common.domain.Clocks;
import com.ridedispatch.trip.application.RideService;
import com.ridedispatch.trip.application.ServiceAreas;
import com.ridedispatch.trip.application.TripPolicy;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({TripPolicy.class, CitiesProperties.class})
class TripConfiguration {

    @Bean
    ServiceAreas serviceAreas(CitiesProperties properties) {
        return new ConfiguredServiceAreas(properties.toCities());
    }

    @Bean
    Clock clock() {
        return Clocks.microsecondUtc();
    }

    /** Housekeeping. Safe on every instance at once: the purge is an idempotent DELETE. */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = "rd.trips.purge.enabled", havingValue = "true", matchIfMissing = true)
    static class Housekeeping {

        private static final Logger log = LoggerFactory.getLogger(Housekeeping.class);

        private final RideService rides;

        Housekeeping(RideService rides) {
            this.rides = rides;
        }

        @Scheduled(fixedDelayString = "${rd.trips.purge.interval:PT1H}", initialDelayString = "PT1M")
        void purgeIdempotencyKeys() {
            int deleted = rides.purgeExpiredIdempotencyKeys();
            if (deleted > 0) {
                log.info("Purged {} expired idempotency keys", deleted);
            }
        }
    }
}
