package com.ridedispatch.trip.application;

/** A quote creates at most one trip (enforced by a unique index, so concurrent requests cannot both use it). */
public class QuoteAlreadyUsedException extends RuntimeException {

    public QuoteAlreadyUsedException(Throwable cause) {
        super("quote already used", cause);
    }
}
