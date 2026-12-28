package com.ridedispatch.pricing.config;

import com.ridedispatch.common.domain.Clocks;
import com.ridedispatch.driverstate.DriverStateRedis;
import com.ridedispatch.pricing.application.PricingProperties;
import com.ridedispatch.pricing.application.QuoteSigningProperties;
import com.ridedispatch.pricing.application.SurgeSettings;
import com.ridedispatch.quote.QuoteCodec;
import com.uber.h3core.H3Core;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({PricingProperties.class, QuoteSigningProperties.class, SurgeSettings.class})
class PricingConfiguration {

    @Bean
    Clock clock() {
        return Clocks.microsecondUtc();
    }

    @Bean
    QuoteCodec quoteCodec(QuoteSigningProperties signing) {
        return new QuoteCodec(signing.quoteKeys());
    }

    /** Loads the bundled native library once; H3Core is thread-safe. */
    @Bean
    H3Core h3() {
        try {
            return H3Core.newInstance();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot load the H3 native library", e);
        }
    }

    @Bean
    DriverStateRedis driverStateRedis(StringRedisTemplate redis) {
        return new DriverStateRedis(redis);
    }
}
