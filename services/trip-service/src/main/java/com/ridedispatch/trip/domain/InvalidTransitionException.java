package com.ridedispatch.trip.domain;

/** A command is not allowed in the trip's current status. */
public class InvalidTransitionException extends RuntimeException {

    private final TripStatus current;
    private final String command;

    public InvalidTransitionException(TripStatus current, String command) {
        super("cannot " + command + " a trip in status " + current);
        this.current = current;
        this.command = command;
    }

    public TripStatus current() {
        return current;
    }

    public String command() {
        return command;
    }
}
