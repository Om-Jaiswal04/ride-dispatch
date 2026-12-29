package com.ridedispatch.payment.domain;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * What a worker must do for a payment next.
 *
 * @param kind      {@code EXECUTE} the operation, {@code RECONCILE} its unknown outcome (look the key up), or nothing
 * @param amount    for AUTHORIZE / CAPTURE
 */
public record Step(Kind kind, @Nullable PspOperation operation, @Nullable BigDecimal amount) {

    public enum Kind { NONE, EXECUTE, RECONCILE }

    static final Step NONE = new Step(Kind.NONE, null, null);

    public boolean needsProvider() {
        return kind != Kind.NONE;
    }
}
