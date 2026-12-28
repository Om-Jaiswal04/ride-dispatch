package com.ridedispatch.trip.adapter.in.web;

import com.ridedispatch.trip.adapter.in.web.RideDtos.RideResponse;
import com.ridedispatch.trip.application.TripCommandService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service commands for dispatch. Not routed by the API gateway, and every call needs a service token with
 * the DISPATCHER role (OAuth2 client credentials from user-service).
 */
@RestController
@PreAuthorize("hasRole('DISPATCHER')")
class InternalTripController {

    record AssignmentRequest(@NotNull UUID driverId) {
    }

    private final TripCommandService commands;

    InternalTripController(TripCommandService commands) {
        this.commands = commands;
    }

    @PostMapping("/internal/v1/trips/{tripId}/assignment")
    RideResponse assign(@PathVariable UUID tripId, @Valid @RequestBody AssignmentRequest request) {
        return RideResponse.of(commands.assignDriver(tripId, request.driverId()));
    }

    @PostMapping("/internal/v1/trips/{tripId}/no-driver-found")
    RideResponse noDriverFound(@PathVariable UUID tripId) {
        return RideResponse.of(commands.markNoDriverFound(tripId));
    }
}
