package com.ridedispatch.location.adapter.in.web;

import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.driverstate.DriverState;
import com.ridedispatch.driverstate.DriverStatus;
import com.ridedispatch.location.application.LocationService;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Operations views (OPERATOR role): exact positions and identities, unlike the rider-facing nearby search. */
@RestController
@Validated
class OpsController {

    record DriverDto(UUID id, DriverStatus status, VehicleType vehicleType, double lat, double lng, Instant lastSeen,
            @Nullable UUID tripId) {

        static DriverDto of(DriverState d) {
            return new DriverDto(d.driverId(), d.status(), d.vehicleType(), d.position().lat(), d.position().lng(), d.lastSeen(),
                    d.tripId());
        }
    }

    record DriversResponse(String cityId, Instant generatedAt, Map<DriverStatus, Long> counts, boolean truncated,
            List<DriverDto> drivers) {
    }

    private final LocationService locations;

    OpsController(LocationService locations) {
        this.locations = locations;
    }

    @GetMapping("/api/v1/ops/drivers")
    @PreAuthorize("hasRole('OPERATOR')")
    DriversResponse drivers(@RequestParam @Pattern(regexp = "[a-z]{2,16}") String city) {
        LocationService.OpsSnapshot snapshot = locations.opsSnapshot(city);
        return new DriversResponse(snapshot.cityId(), snapshot.generatedAt(), snapshot.counts(), snapshot.truncated(),
                snapshot.drivers().stream().map(DriverDto::of).toList());
    }
}
