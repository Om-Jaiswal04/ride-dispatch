package com.ridedispatch.trip.domain;

/** Who caused a transition — recorded in the audit trail and used by cancellation rules. */
public enum Actor {
    RIDER,
    DRIVER,
    /** Automated: dispatch timeouts, reconcilers, payment failures. */
    SYSTEM
}
