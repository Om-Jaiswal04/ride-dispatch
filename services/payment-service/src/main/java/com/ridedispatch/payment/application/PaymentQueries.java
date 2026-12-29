package com.ridedispatch.payment.application;

import com.ridedispatch.payment.domain.Payment;
import java.util.Optional;
import java.util.UUID;

/** Read side. */
public class PaymentQueries {

    private final PaymentRepository payments;
    private final Transactions tx;

    public PaymentQueries(PaymentRepository payments, Transactions tx) {
        this.payments = payments;
        this.tx = tx;
    }

    public Optional<Payment> find(UUID tripId) {
        return tx.inTransaction(() -> payments.find(tripId));
    }
}
