package com.ridedispatch.location.config;

import com.ridedispatch.common.domain.Clocks;
import com.ridedispatch.location.application.LocationProperties;
import com.ridedispatch.location.application.StaleDriverSweeper;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LocationProperties.class)
class LocationConfiguration {

    @Bean
    Clock clock() {
        return Clocks.microsecondUtc();
    }

    /**
     * Batch failures are infrastructure failures (malformed records never reach here — they are dead-lettered), so
     * retry indefinitely with capped backoff rather than skip: the consumer resumes where it stopped once Redis is
     * back, and pings that aged out meanwhile are dropped by the max-ping-age rule.
     */
    @Bean
    CommonErrorHandler kafkaErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(200, 2.0);
        backOff.setMaxInterval(5_000);
        return new DefaultErrorHandler(backOff);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = "rd.location.sweeper.enabled", havingValue = "true", matchIfMissing = true)
    static class SweeperSchedule {

        private final StaleDriverSweeper sweeper;

        SweeperSchedule(StaleDriverSweeper sweeper) {
            this.sweeper = sweeper;
        }

        @Scheduled(fixedDelayString = "${rd.location.sweep-interval:5s}")
        void sweep() {
            sweeper.sweep();
        }
    }
}
