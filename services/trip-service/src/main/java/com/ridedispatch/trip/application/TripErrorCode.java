package com.ridedispatch.trip.application;

import com.ridedispatch.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** trip-service error codes (public API contract — never rename). */
public enum TripErrorCode implements ErrorCode {
    RIDE_ALREADY_ACTIVE(HttpStatus.CONFLICT, "Ride already active"),
    RIDE_NOT_FOUND(HttpStatus.NOT_FOUND, "Ride not found"),
    INVALID_STATE_TRANSITION(HttpStatus.CONFLICT, "Invalid state transition"),
    CONCURRENT_MODIFICATION(HttpStatus.CONFLICT, "Concurrent modification"),
    OUTSIDE_SERVICE_AREA(HttpStatus.UNPROCESSABLE_CONTENT, "Outside service area"),
    TRIP_TOO_SHORT(HttpStatus.UNPROCESSABLE_CONTENT, "Trip too short"),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency key reused"),
    INVALID_IDEMPOTENCY_KEY(HttpStatus.BAD_REQUEST, "Invalid idempotency key"),
    INVALID_CURSOR(HttpStatus.BAD_REQUEST, "Invalid cursor"),
    DRIVER_BUSY(HttpStatus.CONFLICT, "Driver busy"),
    TRIP_NOT_ASSIGNABLE(HttpStatus.CONFLICT, "Trip not assignable"),
    INVALID_START_CODE(HttpStatus.UNPROCESSABLE_CONTENT, "Invalid start code"),
    START_CODE_LOCKED(HttpStatus.CONFLICT, "Start code locked"),
    INVALID_QUOTE(HttpStatus.UNPROCESSABLE_CONTENT, "Invalid quote"),
    QUOTE_EXPIRED(HttpStatus.UNPROCESSABLE_CONTENT, "Quote expired"),
    QUOTE_ALREADY_USED(HttpStatus.CONFLICT, "Quote already used");

    private final HttpStatus status;
    private final String title;

    TripErrorCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String title() {
        return title;
    }
}
