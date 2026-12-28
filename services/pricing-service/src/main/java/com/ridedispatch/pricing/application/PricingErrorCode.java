package com.ridedispatch.pricing.application;

import com.ridedispatch.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** pricing-service error codes (public API contract — never rename). */
public enum PricingErrorCode implements ErrorCode {
    OUTSIDE_SERVICE_AREA(HttpStatus.UNPROCESSABLE_CONTENT, "Outside service area"),
    TRIP_TOO_SHORT(HttpStatus.UNPROCESSABLE_CONTENT, "Trip too short");

    private final HttpStatus status;
    private final String title;

    PricingErrorCode(HttpStatus status, String title) {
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
