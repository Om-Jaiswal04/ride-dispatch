package com.ridedispatch.payment.domain;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Facts a payment emits as its state changes (published to payment.events.v1 by the application). */
public sealed interface PaymentEvent {

    record Authorized(BigDecimal amount) implements PaymentEvent {
    }

    /** @param stage the operation that failed for good */
    record Failed(PspOperation stage, String reason) implements PaymentEvent {
    }

    /** @param shortfall what could not be captured because the final fare exceeded the hold */
    record Captured(BigDecimal amount, @Nullable BigDecimal shortfall) implements PaymentEvent {
    }

    record Voided() implements PaymentEvent {
    }
}
