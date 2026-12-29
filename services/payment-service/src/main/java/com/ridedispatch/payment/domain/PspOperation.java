package com.ridedispatch.payment.domain;

/** The provider operations a payment can need. Each has one idempotency key per trip. */
public enum PspOperation {
    AUTHORIZE, CAPTURE, VOID;

    public String idempotencyKey(java.util.UUID tripId) {
        return "trip:" + tripId + ":" + name().toLowerCase(java.util.Locale.ROOT);
    }
}
