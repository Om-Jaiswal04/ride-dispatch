package com.ridedispatch.payment.application;

import com.ridedispatch.payment.domain.Payment;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port: payments. Every method must run inside a transaction ({@link Transactions}). */
public interface PaymentRepository {

    /** Locks the row for the rest of the transaction. */
    Optional<Payment> findForUpdate(UUID tripId);

    Optional<Payment> find(UUID tripId);

    /** @return false if a payment for the trip already exists */
    boolean insert(Payment payment);

    void update(Payment payment);

    /**
     * Locks up to {@code limit} payments that are due ({@code nextAttemptAt <= now}) and not leased by a live worker,
     * skipping rows other transactions hold, and leases them to {@code owner} until {@code now + lease}.
     */
    List<Payment> claimDue(Instant now, UUID owner, Duration lease, int limit);

    /** Payments whose next step was due before {@code cutoff}: work that is not getting done (an alerting signal). */
    long countOverdue(Instant cutoff);

    /** Audit trail of a provider call. */
    void recordAttempt(UUID tripId, com.ridedispatch.payment.domain.Step step, com.ridedispatch.payment.domain.PspResponse response,
            Instant at);

    /** Inbox: records a consumed event id; false if it was already processed (a redelivery). */
    boolean markProcessed(UUID eventId, Instant at);
}
