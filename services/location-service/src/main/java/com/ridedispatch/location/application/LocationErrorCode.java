package com.ridedispatch.location.application;

import com.ridedispatch.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** location-service error codes (public API contract — never rename). */
public enum LocationErrorCode implements ErrorCode {
    OUTSIDE_SERVICE_AREA(HttpStatus.UNPROCESSABLE_CONTENT, "Outside service area"),
    LOCATION_REQUIRED(HttpStatus.BAD_REQUEST, "Location required"),
    VEHICLE_NOT_REGISTERED(HttpStatus.FORBIDDEN, "Vehicle not registered"),
    DRIVER_ON_TRIP(HttpStatus.CONFLICT, "Driver on trip"),
    UNKNOWN_CITY(HttpStatus.NOT_FOUND, "Unknown city");

    private final HttpStatus status;
    private final String title;

    LocationErrorCode(HttpStatus status, String title) {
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
