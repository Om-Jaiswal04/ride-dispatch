package com.ridedispatch.pricing.adapter.in.web;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.security.AuthenticatedUser;
import com.ridedispatch.pricing.application.QuoteService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class QuoteController {

    record LocationDto(@NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {

        GeoPoint toPoint() {
            return GeoPoint.of(lat, lng);
        }
    }

    record QuoteRequest(@NotNull @Valid LocationDto pickup, @NotNull @Valid LocationDto dropoff, @NotNull VehicleType vehicleType) {
    }

    record MoneyDto(String amount, String currency) {
    }

    /** @param quote the signed token to send with {@code POST /api/v1/rides} — opaque to clients */
    record QuoteResponse(UUID quoteId, String quote, String cityId, VehicleType vehicleType, MoneyDto fare,
            BigDecimal surgeMultiplier, long distanceMeters, @Nullable Integer etaToPickupSeconds, Instant expiresAt) {
    }

    private final QuoteService quotes;

    QuoteController(QuoteService quotes) {
        this.quotes = quotes;
    }

    @PostMapping("/api/v1/quotes")
    @PreAuthorize("hasRole('RIDER')")
    QuoteResponse quote(AuthenticatedUser rider, @Valid @RequestBody QuoteRequest request) {
        QuoteService.IssuedQuote issued = quotes.quote(rider.id(), request.pickup().toPoint(), request.dropoff().toPoint(),
                request.vehicleType());
        var q = issued.quote();
        return new QuoteResponse(q.quoteId(), issued.token(), q.cityId(), q.vehicleType(),
                new MoneyDto(q.estimatedFare().amount().toPlainString(), q.estimatedFare().currency().getCurrencyCode()),
                q.surgeMultiplier(), Math.round(issued.roadMeters()), issued.etaToPickupSeconds(), q.expiresAt());
    }
}
