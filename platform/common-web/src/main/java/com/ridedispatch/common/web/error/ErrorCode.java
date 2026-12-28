package com.ridedispatch.common.web.error;

import org.springframework.http.HttpStatus;

/**
 * A stable, machine-readable error identifier. Clients branch on {@link #code()} — never on the human-readable
 * {@code detail} — so codes are part of the public API contract and must not be renamed.
 *
 * <p>Each service defines its own enum implementing this interface (e.g. {@code TripErrorCode.TRIP_ALREADY_ACTIVE}).
 */
public interface ErrorCode {

    /** Upper-snake-case identifier, e.g. {@code OFFER_EXPIRED}. */
    String code();

    HttpStatus status();

    /** Short, human-readable summary of the problem type; the same for every occurrence. */
    String title();
}
