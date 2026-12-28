package com.ridedispatch.common.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One driver location sample on {@link Topics#DRIVER_LOCATION} (Kafka key: driver id).
 *
 * <p>Deliberately <em>not</em> wrapped in {@link EventEnvelope}: pings are high-volume telemetry (~12.5k/s at target
 * scale), individually disposable and superseded within seconds — not domain facts that need an event id for
 * de-duplication. The record is kept small and flat; {@code v} versions the schema.
 *
 * @param v          schema version (currently 1)
 * @param heading    degrees clockwise from north {@code [0, 360)}, if the device reports it
 * @param speedMps   metres per second, if the device reports it
 * @param deviceTime the device's clock — informational only, devices clocks are unreliable
 * @param receivedAt realtime-gateway receive time: the authoritative ordering and freshness timestamp
 */
public record DriverLocationPing(
        int v,
        UUID driverId,
        double lat,
        double lng,
        @Nullable Double heading,
        @Nullable Double speedMps,
        @Nullable Instant deviceTime,
        Instant receivedAt) {

    public static final int CURRENT_VERSION = 1;
    public static final String EVENT_TYPE = "DriverLocationPing";

    public DriverLocationPing {
        Objects.requireNonNull(driverId, "driverId");
        Objects.requireNonNull(receivedAt, "receivedAt");
        if (v < 1) {
            throw new IllegalArgumentException("schema version must be >= 1");
        }
        if (!Double.isFinite(lat) || lat < -90 || lat > 90 || !Double.isFinite(lng) || lng < -180 || lng > 180) {
            throw new IllegalArgumentException("coordinates out of range");
        }
        if (heading != null && (!Double.isFinite(heading) || heading < 0 || heading >= 360)) {
            throw new IllegalArgumentException("heading must be within [0, 360)");
        }
        if (speedMps != null && (!Double.isFinite(speedMps) || speedMps < 0 || speedMps > 100)) {
            throw new IllegalArgumentException("speed must be within [0, 100] m/s");
        }
    }
}
