package com.ridedispatch.trip.application;

/** A unique "one active trip" index rejected a write. */
public class ActiveTripConflictException extends RuntimeException {

    public enum Party { RIDER, DRIVER }

    private final Party party;

    public ActiveTripConflictException(Party party, Throwable cause) {
        super(party + " already has an active trip", cause);
        this.party = party;
    }

    public Party party() {
        return party;
    }
}
