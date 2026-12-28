package com.ridedispatch.location.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.common.security.AuthenticatedUser;
import com.ridedispatch.location.application.LocationService;
import com.ridedispatch.location.domain.DriverState;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class DriverAvailabilityController {

    enum RequestedStatus { AVAILABLE, OFFLINE }

    record LocationDto(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    record AvailabilityRequest(@NotNull RequestedStatus status, @Nullable @Valid LocationDto location) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AvailabilityResponse(String status, @Nullable String cityId, @Nullable VehicleType vehicleType,
            @Nullable Instant since, @Nullable Instant lastSeen) {

        static AvailabilityResponse of(@Nullable DriverState state) {
            return state == null
                    ? new AvailabilityResponse("OFFLINE", null, null, null, null)
                    : new AvailabilityResponse(state.status().name(), state.cityId(), state.vehicleType(), state.since(), state.lastSeen());
        }
    }

    record CarDto(double lat, double lng) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record NearbyResponse(@Nullable String cityId, VehicleType vehicleType, List<CarDto> cars) {
    }

    private final LocationService locations;

    DriverAvailabilityController(LocationService locations) {
        this.locations = locations;
    }

    /** Start or end a shift. Going AVAILABLE requires the current location (it decides the city). Idempotent. */
    @PutMapping("/api/v1/drivers/me/availability")
    @PreAuthorize("hasRole('DRIVER')")
    AvailabilityResponse setAvailability(@Valid @RequestBody AvailabilityRequest request, AuthenticatedUser driver) {
        if (request.status() == RequestedStatus.OFFLINE) {
            locations.goOffline(driver.id());
            return AvailabilityResponse.of(null);
        }
        GeoPoint position = request.location() == null ? null : GeoPoint.of(request.location().lat(), request.location().lng());
        return AvailabilityResponse.of(locations.goOnline(driver.id(), driver.vehicleType(), position));
    }

    @GetMapping("/api/v1/drivers/me/availability")
    @PreAuthorize("hasRole('DRIVER')")
    AvailabilityResponse getAvailability(AuthenticatedUser driver) {
        return AvailabilityResponse.of(locations.currentState(driver.id()).orElse(null));
    }

    /** Cars near a rider, for the map. Positions are rounded and carry no driver identity. */
    @GetMapping("/api/v1/drivers/nearby")
    @PreAuthorize("hasRole('RIDER')")
    NearbyResponse nearby(
            @RequestParam @DecimalMin("-90") @DecimalMax("90") double lat,
            @RequestParam @DecimalMin("-180") @DecimalMax("180") double lng,
            @RequestParam(defaultValue = "ECONOMY") VehicleType vehicleType,
            @RequestParam(defaultValue = "2000") @Min(100) @Max(5000) int radiusMeters,
            @RequestParam(defaultValue = "20") @Min(1) @Max(LocationService.MAX_NEARBY) int limit) {
        LocationService.NearbyCars result = locations.nearby(GeoPoint.of(lat, lng), vehicleType, radiusMeters, limit);
        return new NearbyResponse(result.cityId(), vehicleType,
                result.cars().stream().map(p -> new CarDto(p.lat(), p.lng())).toList());
    }
}
