package com.ridedispatch.dispatch.application;

import com.ridedispatch.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** dispatch-service error codes (public API contract — never rename). */
public enum DispatchErrorCode implements ErrorCode {
    OFFER_NOT_FOUND(HttpStatus.NOT_FOUND, "Offer not found"),
    OFFER_CLOSED(HttpStatus.CONFLICT, "Offer closed"),
    TRIP_UNAVAILABLE(HttpStatus.CONFLICT, "Trip unavailable"),
    NOT_ON_SHIFT(HttpStatus.CONFLICT, "Not on shift");

    private final HttpStatus status;
    private final String title;

    DispatchErrorCode(HttpStatus status, String title) {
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
