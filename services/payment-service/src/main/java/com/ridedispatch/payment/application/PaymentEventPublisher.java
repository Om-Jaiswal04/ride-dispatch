package com.ridedispatch.payment.application;

import com.ridedispatch.payment.domain.Payment;
import com.ridedispatch.payment.domain.PaymentEvent;
import java.time.Instant;
import java.util.List;

/** Port: publish a payment's events through the outbox, inside the transaction that changed it. */
public interface PaymentEventPublisher {

    void publish(Payment payment, List<PaymentEvent> events, Instant at);
}
