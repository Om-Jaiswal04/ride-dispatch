package com.ridedispatch.trip.domain;

import com.ridedispatch.common.domain.FareCard;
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

    static final FareCard ECONOMY = new FareCard(Money.of("40.00", "INR"), Money.of("12.00", "INR"), Money.of("60.00", "INR"),
            new BigDecimal("1.35"));
    static final String CELL = "8861892593fffff";

    private TripFixtures() {
    }

    static Trip newTrip(UUID rider) {
        return newTrip(rider, new BigDecimal("1.00"));
    }

    static Trip newTrip(UUID rider, BigDecimal surge) {
        return Trip.request(UUID.randomUUID(), rider, "blr", VehicleType.ECONOMY, MG_ROAD, KORAMANGALA,
                ECONOMY.fare(MG_ROAD.distanceMetersTo(KORAMANGALA), surge), surge, UUID.randomUUID(), CELL, ECONOMY, T0);
    }
}
