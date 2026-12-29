package com.ridedispatch.payment.domain;

/** Where the money is. Terminal statuses never change again. */
public enum PaymentStatus {
    /** Not authorized yet (in progress, or not started). */
    AUTH_PENDING,
    /** Funds held at the provider. */
    AUTHORIZED,
    DECLINED,
    /** The provider stayed unavailable for every attempt; nothing is held. */
    AUTH_FAILED,
    CAPTURED,
    CAPTURE_FAILED,
    /** The hold was released (or nothing was ever held). */
    VOIDED,
    VOID_FAILED;

    public boolean isTerminal() {
        return this != AUTH_PENDING && this != AUTHORIZED;
    }
}
