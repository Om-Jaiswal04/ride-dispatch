package com.ridedispatch.trip.domain;

import java.util.UUID;

/** Too many wrong start codes: the ride cannot be started (the rider has to cancel or contact support). */
public class StartCodeLockedException extends RuntimeException {

    public StartCodeLockedException(UUID tripId) {
        super("start of trip " + tripId + " is locked after " + Trip.MAX_START_CODE_FAILURES + " wrong codes");
    }
}
