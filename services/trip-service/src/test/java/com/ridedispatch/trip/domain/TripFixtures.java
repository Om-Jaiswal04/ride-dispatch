package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

final class TripFixtures {

    static final Instant T0 = Instant.parse("2026-12-28T10:00:00Z");
    static final GeoPoint MG_ROAD = GeoPoint.of(12.9756, 77.6066);
    static final GeoPoint KORAMANGALA = GeoPoint.of(12.9352, 77.6245);
    static final GeoPoint KORAMANGALA_END = GeoPoint.of(12.9350, 77.6250);

    private TripFixtures() {
    }

    static Trip newTrip(UUID rider) {
        return Trip.request(UUID.randomUUID(), rider, "blr", VehicleType.ECONOMY, MG_ROAD, KORAMANGALA,
                Money.of("150.00", "INR"), new BigDecimal("1.00"), T0);
    }
}
