package com.ridedispatch.trip.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.trip.domain.Trip;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Wire format of the rides API. */
final class RideDtos {

    private RideDtos() {
    }

    record LocationDto(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {

        GeoPoint toGeoPoint() {
            return GeoPoint.of(lat, lng);
        }

        static LocationDto of(GeoPoint p) {
            return new LocationDto(p.lat(), p.lng());
        }
    }

    /** @param quote the signed token from {@code POST /api/v1/quotes}; pickup, dropoff, type and price come from it */
    record RequestRideRequest(@jakarta.validation.constraints.NotBlank @Size(max = 2048) String quote) {
    }

    record CancelRideRequest(@Nullable @Size(max = Trip.MAX_REASON_LENGTH) String reason) {
    }

    record StartRideRequest(@NotNull @jakarta.validation.constraints.Pattern(regexp = "[0-9]{4}", message = "must be 4 digits") String code) {
    }

    record CompleteRideRequest(@Nullable @Valid LocationDto end) {
    }

    /** Amounts are strings so no client parses money into a binary floating-point number. */
    record MoneyDto(String amount, String currency) {

        static MoneyDto of(Money money) {
            return new MoneyDto(money.amount().toPlainString(), money.currency().getCurrencyCode());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RideResponse(
            UUID id,
            String status,
            UUID riderId,
            @Nullable UUID driverId,
            String cityId,
            VehicleType vehicleType,
            LocationDto pickup,
            LocationDto dropoff,
            MoneyDto estimatedFare,
            String surgeMultiplier,
            @Nullable MoneyDto finalFare,
            Instant requestedAt,
            @Nullable Instant assignedAt,
            @Nullable Instant arrivedAt,
            @Nullable Instant startedAt,
            @Nullable Instant completedAt,
            @Nullable Instant cancelledAt,
            @Nullable String cancelledBy,
            @Nullable String cancelReason,
            @Nullable MoneyDto cancellationFee,
            @Nullable LocationDto end,
            @Nullable String startCode,
            @Nullable UUID quoteId,
            @Nullable String paymentStatus) {

        /** Driver/other views: never include the start code. */
        static RideResponse of(Trip trip) {
            return of(trip, false);
        }

        /** @param forRider the rider's own view includes the start code they give the driver */
        static RideResponse of(Trip trip, boolean forRider) {
            Trip.Snapshot s = trip.snapshot();
            return new RideResponse(s.id(), s.status().name(), s.riderId(), s.driverId(), s.cityId(), s.vehicleType(),
                    LocationDto.of(s.pickup()), LocationDto.of(s.dropoff()), MoneyDto.of(s.estimatedFare()),
                    s.surgeMultiplier().toPlainString(), s.finalFare() == null ? null : MoneyDto.of(s.finalFare()),
                    s.requestedAt(), s.assignedAt(), s.arrivedAt(), s.startedAt(), s.completedAt(), s.cancelledAt(),
                    s.cancelledBy() == null ? null : s.cancelledBy().name(), s.cancelReason(),
                    s.cancellationFee() == null ? null : MoneyDto.of(s.cancellationFee()),
                    s.endLocation() == null ? null : LocationDto.of(s.endLocation()),
                    forRider ? s.startCode() : null,
                    s.quoteId(),
                    s.paymentStatus());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RidePage(List<RideResponse> items, @Nullable String nextCursor) {
    }
}
