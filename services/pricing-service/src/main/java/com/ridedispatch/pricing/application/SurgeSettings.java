package com.ridedispatch.pricing.application;

import com.ridedispatch.pricing.domain.SurgeModel;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.pricing.surge.*} — see {@link SurgeModel} for the formula.
 *
 * @param window           demand is counted over this sliding window (1-minute buckets)
 * @param interval         how often every city is recomputed and its surging cells (re)published
 * @param supplyStaleAfter a supply sample older than this is ignored (surge can then only decay)
 * @param sampleInterval   how often available drivers are counted per cell
 * @param publishTtl       Redis TTL of a published multiplier: if the topology stops, surge expires on its own
 * @param partitions       partitions of the by-city repartition topic (parallelism across cities)
 */
@ConfigurationProperties("rd.pricing.surge")
public record SurgeSettings(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("5m") Duration window,
        @DefaultValue("15s") Duration interval,
        @DefaultValue("0.5") double sensitivity,
        @DefaultValue("1.0") double threshold,
        @DefaultValue("3") int minDemand,
        @DefaultValue("0.5") double alpha,
        @DefaultValue("0.5") double spill,
        @DefaultValue("90s") Duration supplyStaleAfter,
        @DefaultValue("15s") Duration sampleInterval,
        @DefaultValue("3m") Duration publishTtl,
        @DefaultValue("6") int partitions) {

    public SurgeSettings {
        if (window.toMinutes() < 1 || interval.isNegative() || interval.isZero() || publishTtl.compareTo(interval.multipliedBy(2)) < 0) {
            throw new IllegalArgumentException("invalid rd.pricing.surge settings (window >= 1m, publish-ttl >= 2 x interval)");
        }
    }

    public SurgeModel model(java.math.BigDecimal maxSurge) {
        return new SurgeModel(sensitivity, threshold, minDemand, alpha, spill, maxSurge.doubleValue());
    }
}
