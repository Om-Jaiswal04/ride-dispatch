package com.ridedispatch.payment.application;

import com.ridedispatch.common.domain.Money;
import com.ridedispatch.payment.domain.Payment;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns trip outcomes into payment intents. Never calls the provider (that is {@link PaymentProcessor}'s job, so a slow
 * or failing provider can never stall event consumption). Each event is applied at most once: its id is recorded in
 * the inbox in the same transaction as the change; a redelivery finds it and does nothing.
 */
public class PaymentIntents {

    private static final Logger log = LoggerFactory.getLogger(PaymentIntents.class);

    private final PaymentRepository payments;
    private final PaymentEventPublisher events;
    private final Transactions tx;
    private final Clock clock;

    public PaymentIntents(PaymentRepository payments, PaymentEventPublisher events, Transactions tx, Clock clock) {
        this.payments = payments;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
    }

    /** TripRequested: hold the estimate (plus buffer). */
    public void rideRequested(UUID eventId, UUID tripId, UUID riderId, Money estimate) {
        once(eventId, () -> {
            if (payments.insert(Payment.open(tripId, riderId, estimate, clock.instant()))) {
                log.debug("Payment opened for trip {}", tripId);
            }
        });
    }

    /** TripCompleted: capture the final fare (a payment is opened on the spot if the request was never seen). */
    public void rideCompleted(UUID eventId, UUID tripId, UUID riderId, Money finalFare) {
        once(eventId, () -> withPayment(tripId, riderId, finalFare, p -> p.requestCapture(finalFare, clock.instant())));
    }

    /** TripCancelled: capture the late-cancellation fee if there is one, otherwise release the hold. */
    public void rideCancelled(UUID eventId, UUID tripId, UUID riderId, @Nullable Money fee) {
        once(eventId, () -> {
            if (fee != null && !fee.isZero()) {
                withPayment(tripId, riderId, fee, p -> p.requestCapture(fee, clock.instant()));
            } else {
                existing(tripId, p -> p.requestVoid(clock.instant()));
            }
        });
    }

    /** TripNoDriverFound: release the hold. */
    public void noDriverFound(UUID eventId, UUID tripId) {
        once(eventId, () -> existing(tripId, p -> p.requestVoid(clock.instant())));
    }

    private void once(UUID eventId, Runnable change) {
        tx.inTransaction(() -> {
            if (!payments.markProcessed(eventId, clock.instant())) {
                log.debug("Event {} already processed", eventId);
                return null;
            }
            change.run();
            return null;
        });
    }

    private void withPayment(UUID tripId, UUID riderId, Money amountIfNew, Consumer<Payment> change) {
        Optional<Payment> found = payments.findForUpdate(tripId);
        if (found.isEmpty()) {
            payments.insert(Payment.open(tripId, riderId, amountIfNew, clock.instant()));
            found = payments.findForUpdate(tripId);
        }
        save(found.orElseThrow(), change);
    }

    private void existing(UUID tripId, Consumer<Payment> change) {
        payments.findForUpdate(tripId).ifPresent(p -> save(p, change));   // nothing was ever held: nothing to release
    }

    private void save(Payment payment, Consumer<Payment> change) {
        change.accept(payment);
        Instant now = clock.instant();
        payments.update(payment);
        events.publish(payment, payment.drainEvents(), now);
    }
}
