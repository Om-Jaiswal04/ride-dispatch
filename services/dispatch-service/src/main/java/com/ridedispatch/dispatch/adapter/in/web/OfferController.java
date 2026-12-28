package com.ridedispatch.dispatch.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ridedispatch.common.security.AuthenticatedUser;
import com.ridedispatch.dispatch.application.DispatchService;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize("hasRole('DRIVER')")
class OfferController {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AcceptResponse(UUID tripId, String status) {
    }

    record OfferResponse(UUID offerId, UUID tripId, Instant expiresAt) {
    }

    private final DispatchService dispatch;

    OfferController(DispatchService dispatch) {
        this.dispatch = dispatch;
    }

    /**
     * 200 ASSIGNED: the trip is yours. 202 CONFIRMING: accepted, trip-service confirmation pending (watch the trip).
     * 409 OFFER_CLOSED / TRIP_UNAVAILABLE: too late. Idempotent: retrying a successful accept returns 200 again.
     */
    @PostMapping("/api/v1/offers/{offerId}/accept")
    ResponseEntity<AcceptResponse> accept(@PathVariable UUID offerId, AuthenticatedUser driver) {
        DispatchService.AcceptResult result = dispatch.accept(driver.id(), offerId);
        return result.confirmed()
                ? ResponseEntity.ok(new AcceptResponse(result.tripId(), "ASSIGNED"))
                : ResponseEntity.status(HttpStatus.ACCEPTED).body(new AcceptResponse(result.tripId(), "CONFIRMING"));
    }

    @PostMapping("/api/v1/offers/{offerId}/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decline(@PathVariable UUID offerId, AuthenticatedUser driver) {
        dispatch.decline(driver.id(), offerId);
    }

    /** The driver's pending offer (fallback if the WebSocket push was missed); 204 if none. */
    @GetMapping("/api/v1/offers/current")
    ResponseEntity<OfferResponse> current(AuthenticatedUser driver) {
        return dispatch.currentOffer(driver.id())
                .map(o -> ResponseEntity.ok(new OfferResponse(o.offerId(), o.tripId(), o.expiresAt())))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }
}
