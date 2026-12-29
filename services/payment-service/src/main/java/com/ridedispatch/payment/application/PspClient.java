package com.ridedispatch.payment.application;

import com.ridedispatch.payment.domain.PspResponse;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

/**
 * Port to the payment provider. Implementations must classify every failure honestly: {@link PspResponse.NotExecuted}
 * only when the provider certainly did nothing (it said so, e.g. 503, or the request never left); anything else —
 * timeouts, broken responses, 5xx other than 503 — is {@link PspResponse.Unknown}.
 */
public interface PspClient {

    PspResponse authorize(String idempotencyKey, UUID customer, UUID reference, BigDecimal amount, Currency currency);

    PspResponse capture(String idempotencyKey, String authorizationId, BigDecimal amount);

    PspResponse voidAuthorization(String idempotencyKey, String authorizationId);

    /**
     * The stored outcome of an operation by its idempotency key: {@link PspResponse.NeverSeen} if the provider never
     * executed it, the outcome if it did, and {@link PspResponse.Unknown} if the lookup itself failed (never
     * NotExecuted — a failed lookup proves nothing).
     */
    PspResponse lookup(String idempotencyKey);
}
