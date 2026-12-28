package com.ridedispatch.trip.application;

/** A concurrent request recorded the same Idempotency-Key first. */
public class DuplicateIdempotencyKeyException extends RuntimeException {

    public DuplicateIdempotencyKeyException(Throwable cause) {
        super("idempotency key already recorded", cause);
    }
}
