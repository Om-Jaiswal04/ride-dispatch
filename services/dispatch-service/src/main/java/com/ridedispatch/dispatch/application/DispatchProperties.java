package com.ridedispatch.dispatch.application;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.dispatch.*}.
 *
 * @param offerTimeout      how long a driver has to accept
 * @param searchRadiiMeters rings searched in order; the session moves outward when a ring has no reservable driver
 * @param candidatesPerRing nearest drivers considered per ring
 * @param searchDeadline    after this, the trip ends as NO_DRIVER_FOUND
 * @param emptySearchRetry  wait before searching again when every ring was empty
 * @param driverFreshness   only drivers that pinged within this window are offered rides
 * @param claimLease        visibility lease of a claimed due entry: if the instance dies mid-step, another instance
 *                          picks the session up after this
 * @param cities            cities whose queues this deployment polls
 */
@ConfigurationProperties("rd.dispatch")
public record DispatchProperties(
        @DefaultValue("15s") Duration offerTimeout,
        @DefaultValue({"1000", "2500", "5000"}) List<Integer> searchRadiiMeters,
        @DefaultValue("10") int candidatesPerRing,
        @DefaultValue("120s") Duration searchDeadline,
        @DefaultValue("5s") Duration emptySearchRetry,
        @DefaultValue("20s") Duration driverFreshness,
        @DefaultValue("30s") Duration claimLease,
        @DefaultValue("2s") Duration confirmRetry,
        @DefaultValue("blr") List<String> cities) {

    public DispatchProperties {
        if (searchRadiiMeters.isEmpty() || candidatesPerRing < 1 || cities.isEmpty()) {
            throw new IllegalArgumentException("invalid rd.dispatch settings");
        }
    }
}
