package com.ridedispatch.mockpsp;

import java.util.Objects;

/**
 * Injected misbehaviour, applied to each authorize/capture/void request.
 *
 * @param latencyMs              added to every request
 * @param errorRate              share of requests answered 503 <em>before</em> doing anything
 * @param timeoutAfterSuccessRate share of requests that succeed and are recorded, but whose response is delayed by
 *                               {@code hangMs} (longer than any client timeout): the client sees a timeout
 * @param declineRate            share of customers whose authorizations are always declined (decided by a hash of
 *                               the customer id, so a customer is consistently declined)
 * @param hangMs                 response delay for timeout-after-success
 */
public record Faults(long latencyMs, double errorRate, double timeoutAfterSuccessRate, double declineRate, long hangMs) {

    public static final Faults NONE = new Faults(0, 0, 0, 0, 10_000);

    public Faults {
        if (latencyMs < 0 || hangMs < 0 || !rate(errorRate) || !rate(timeoutAfterSuccessRate) || !rate(declineRate)) {
            throw new IllegalArgumentException("invalid faults");
        }
    }

    private static boolean rate(double r) {
        return r >= 0 && r <= 1;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Faults f && f.latencyMs == latencyMs && f.errorRate == errorRate
                && f.timeoutAfterSuccessRate == timeoutAfterSuccessRate && f.declineRate == declineRate && f.hangMs == hangMs;
    }

    @Override
    public int hashCode() {
        return Objects.hash(latencyMs, errorRate, timeoutAfterSuccessRate, declineRate, hangMs);
    }
}
