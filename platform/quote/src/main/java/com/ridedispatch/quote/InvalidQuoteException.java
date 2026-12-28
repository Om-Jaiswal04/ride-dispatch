package com.ridedispatch.quote;

/** The token is not a quote this platform issued (or it was altered). Never says which byte was wrong. */
public final class InvalidQuoteException extends RuntimeException {

    public enum Reason { MALFORMED, UNKNOWN_KEY, BAD_SIGNATURE }

    private final Reason reason;

    InvalidQuoteException(Reason reason) {
        super("invalid quote: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
