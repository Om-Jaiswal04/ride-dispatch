package com.ridedispatch.payment.domain;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * What the provider said, reduced to what the state machine needs. The crucial distinction is between
 * {@link NotExecuted} (the provider guarantees nothing happened, e.g. 503 or connection refused) and {@link Unknown}
 * (a timeout or a broken response: it may have happened).
 */
public sealed interface PspResponse {

    /** The operation took effect. {@code authorizationId} for AUTHORIZE, {@code amount} for CAPTURE. */
    record Succeeded(@Nullable String authorizationId, @Nullable BigDecimal amount) implements PspResponse {
    }

    /** The provider refused for a business reason (card declined); retrying will not help. */
    record Declined(String code) implements PspResponse {
    }

    /** The provider refused the operation as invalid in its current state (e.g. already captured). Needs a human. */
    record Rejected(String code) implements PspResponse {
    }

    record NotExecuted(String detail) implements PspResponse {
    }

    record Unknown(String detail) implements PspResponse {
    }

    /** Reconciliation: the provider never saw the idempotency key, so the operation certainly did not happen. */
    record NeverSeen() implements PspResponse {
    }
}
