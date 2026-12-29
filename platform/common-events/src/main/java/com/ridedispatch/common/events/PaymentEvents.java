package com.ridedispatch.common.events;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Payloads of {@link Topics#PAYMENT_EVENTS} (key: trip id), published by payment-service through its outbox
 * (at-least-once: consumers must be idempotent). Amounts are decimal strings in the trip's currency.
 */
public final class PaymentEvents {

    public static final int SCHEMA_VERSION = 1;

    public static final String AUTHORIZED = "PaymentAuthorized";
    public static final String CAPTURED = "PaymentCaptured";
    public static final String VOIDED = "PaymentVoided";
    public static final String FAILED = "PaymentFailed";

    /** Stages of {@link PaymentFailed}. */
    public static final String STAGE_AUTHORIZE = "AUTHORIZE";
    public static final String STAGE_CAPTURE = "CAPTURE";
    public static final String STAGE_VOID = "VOID";

    private PaymentEvents() {
    }

    public record PaymentAuthorized(UUID tripId, UUID riderId, String amount, String currency, Instant at) {
    }

    /** @param shortfall what could not be captured because the final fare exceeded the hold */
    public record PaymentCaptured(UUID tripId, UUID riderId, String amount, String currency, @Nullable String shortfall, Instant at) {
    }

    public record PaymentVoided(UUID tripId, UUID riderId, Instant at) {
    }

    /**
     * @param stage  {@link #STAGE_AUTHORIZE} (the ride must not go ahead), {@link #STAGE_CAPTURE} or {@link #STAGE_VOID}
     * @param reason e.g. {@code insufficient_funds}, {@code provider_unavailable}
     */
    public record PaymentFailed(UUID tripId, UUID riderId, String stage, String reason, Instant at) {
    }
}
