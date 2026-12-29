package com.ridedispatch.payment.adapter.out.messaging;

import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.PaymentEvents;
import com.ridedispatch.outbox.OutboxWriter;
import com.ridedispatch.payment.application.PaymentEventPublisher;
import com.ridedispatch.payment.domain.Payment;
import com.ridedispatch.payment.domain.PaymentEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Component;

/** Domain payment events → payment.events.v1 envelopes in the outbox (same transaction as the payment change). */
@Component
class OutboxPaymentEvents implements PaymentEventPublisher {

    private static final String PRODUCER = "payment-service";

    private final OutboxWriter outbox;

    OutboxPaymentEvents(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publish(Payment p, List<PaymentEvent> events, Instant at) {
        String currency = p.currency().getCurrencyCode();
        for (PaymentEvent event : events) {
            String type;
            Object payload;
            switch (event) {
                case PaymentEvent.Authorized a -> {
                    type = PaymentEvents.AUTHORIZED;
                    payload = new PaymentEvents.PaymentAuthorized(p.tripId(), p.riderId(), a.amount().toPlainString(), currency, at);
                }
                case PaymentEvent.Captured c -> {
                    type = PaymentEvents.CAPTURED;
                    payload = new PaymentEvents.PaymentCaptured(p.tripId(), p.riderId(), c.amount().toPlainString(), currency,
                            c.shortfall() == null ? null : c.shortfall().toPlainString(), at);
                }
                case PaymentEvent.Voided v -> {
                    type = PaymentEvents.VOIDED;
                    payload = new PaymentEvents.PaymentVoided(p.tripId(), p.riderId(), at);
                }
                case PaymentEvent.Failed f -> {
                    type = PaymentEvents.FAILED;
                    payload = new PaymentEvents.PaymentFailed(p.tripId(), p.riderId(), f.stage().name(), f.reason(), at);
                }
            }
            outbox.append(EventEnvelope.create(type, PaymentEvents.SCHEMA_VERSION, p.tripId().toString(), PRODUCER, payload,
                    Clock.fixed(at, ZoneOffset.UTC)));
        }
    }
}
