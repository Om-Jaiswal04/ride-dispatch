package com.ridedispatch.payment.application;

import com.ridedispatch.common.web.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** payment-service error codes (public API contract — never rename). */
public enum PaymentErrorCode implements ErrorCode {
    PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Payment not found");

    private final HttpStatus status;
    private final String title;

    PaymentErrorCode(HttpStatus status, String title) {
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
