package com.ridedispatch.user.application;

/**
 * Result of a refresh attempt. Rejection is a value, not an exception, on purpose: when a replayed token is
 * detected the family revocation must be <b>committed</b>, and throwing from the transactional method would roll
 * it back.
 */
public sealed interface RefreshOutcome {

    record Rotated(TokenPair tokens) implements RefreshOutcome {
    }

    record Rejected(Reason reason) implements RefreshOutcome {
    }

    enum Reason { UNKNOWN, EXPIRED, REPLAYED }
}
