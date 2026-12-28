package com.ridedispatch.trip.adapter.in.web;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Role;
import com.ridedispatch.common.security.AuthenticatedUser;
import com.ridedispatch.trip.domain.Trip;
import com.ridedispatch.trip.adapter.in.web.RideDtos.CancelRideRequest;
import com.ridedispatch.trip.adapter.in.web.RideDtos.CompleteRideRequest;
import com.ridedispatch.trip.adapter.in.web.RideDtos.RequestRideRequest;
import com.ridedispatch.trip.adapter.in.web.RideDtos.StartRideRequest;
import com.ridedispatch.trip.adapter.in.web.RideDtos.RidePage;
import com.ridedispatch.trip.adapter.in.web.RideDtos.RideResponse;
import com.ridedispatch.trip.application.RideService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RideController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

    private final RideService rides;

    RideController(RideService rides) {
        this.rides = rides;
    }

    /**
     * 202 Accepted: the trip exists, but matching a driver happens asynchronously (Phase 3). Poll the Location URL or
     * listen on the WebSocket for updates.
     */
    @PostMapping("/api/v1/rides")
    @PreAuthorize("hasRole('RIDER')")
    ResponseEntity<RideResponse> requestRide(
            @RequestHeader(IDEMPOTENCY_KEY) String idempotencyKey,
            @Valid @RequestBody RequestRideRequest request,
            AuthenticatedUser rider) {
        RideService.RequestRideResult result = rides.requestRide(new RideService.RequestRideCommand(
                rider.id(), idempotencyKey, request.pickup().toGeoPoint(), request.dropoff().toGeoPoint(), request.vehicleType()));
        ResponseEntity.BodyBuilder response = ResponseEntity.accepted()
                .location(URI.create("/api/v1/rides/" + result.trip().id()));
        if (result.replayed()) {
            response.header(IDEMPOTENT_REPLAYED, "true");
        }
        return response.body(RideResponse.of(result.trip()));
    }

    @GetMapping("/api/v1/rides/{rideId}")
    RideResponse getRide(@PathVariable UUID rideId, AuthenticatedUser caller) {
        Trip trip = rides.getRide(caller.id(), rideId);
        return RideResponse.of(trip, trip.riderId().equals(caller.id()));
    }

    /** Rider: cancel (a late cancellation carries the city's fee). Driver: hand the ride back / report a no-show. */
    @PostMapping("/api/v1/rides/{rideId}/cancel")
    @PreAuthorize("hasAnyRole('RIDER', 'DRIVER')")
    RideResponse cancel(
            @PathVariable UUID rideId,
            @Valid @RequestBody(required = false) @Nullable CancelRideRequest request,
            AuthenticatedUser caller) {
        String reason = request == null ? null : request.reason();
        if (caller.hasRole(Role.DRIVER)) {
            return RideResponse.of(rides.cancelByDriver(caller.id(), rideId, reason));
        }
        return RideResponse.of(rides.cancelByRider(caller.id(), rideId, reason), true);
    }

    @PostMapping("/api/v1/rides/{rideId}/arrived")
    @PreAuthorize("hasRole('DRIVER')")
    RideResponse arrived(@PathVariable UUID rideId, AuthenticatedUser driver) {
        return RideResponse.of(rides.markArrived(driver.id(), rideId));
    }

    @PostMapping("/api/v1/rides/{rideId}/start")
    @PreAuthorize("hasRole('DRIVER')")
    RideResponse start(@PathVariable UUID rideId, @Valid @RequestBody StartRideRequest request, AuthenticatedUser driver) {
        return RideResponse.of(rides.start(driver.id(), rideId, request.code()));
    }

    @PostMapping("/api/v1/rides/{rideId}/complete")
    @PreAuthorize("hasRole('DRIVER')")
    RideResponse complete(
            @PathVariable UUID rideId,
            @Valid @RequestBody(required = false) @Nullable CompleteRideRequest request,
            AuthenticatedUser driver) {
        GeoPoint end = request == null || request.end() == null ? null : request.end().toGeoPoint();
        return RideResponse.of(rides.complete(driver.id(), rideId, end));
    }

    @GetMapping("/api/v1/riders/me/rides")
    @PreAuthorize("hasRole('RIDER')")
    RidePage history(
            @RequestParam(defaultValue = "20") @Min(1) @Max(RideService.MAX_PAGE_SIZE) int limit,
            @RequestParam(required = false) @Nullable String cursor,
            AuthenticatedUser rider) {
        RideService.Page page = rides.riderHistory(rider.id(), Cursors.decode(cursor), limit);
        return new RidePage(page.items().stream().map(RideResponse::of).toList(),
                page.nextBefore() == null ? null : Cursors.encode(page.nextBefore()));
    }
}
