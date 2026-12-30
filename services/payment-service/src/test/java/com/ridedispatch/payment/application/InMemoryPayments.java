package com.ridedispatch.payment.application;

import com.ridedispatch.payment.domain.Payment;
import com.ridedispatch.payment.domain.PspResponse;
import com.ridedispatch.payment.domain.Step;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Repository + transactions in memory, with the same contract as the JDBC adapter: snapshots (no shared mutable
 * aggregates), optimistic versions, leases. Transactions are serialized and roll back on exceptions.
 */
final class InMemoryPayments implements PaymentRepository, Transactions {

    private final Map<UUID, Payment.Snapshot> rows = new HashMap<>();
    private final Set<UUID> processed = new HashSet<>();
    final List<String> attempts = new ArrayList<>();

    @Override
    public synchronized <T> T inTransaction(java.util.function.Supplier<T> work) {
        Map<UUID, Payment.Snapshot> before = new HashMap<>(rows);
        Set<UUID> processedBefore = new HashSet<>(processed);
        try {
            return work.get();
        } catch (RuntimeException e) {
            rows.clear();
            rows.putAll(before);
            processed.clear();
            processed.addAll(processedBefore);
            throw e;
        }
    }

    @Override
    public synchronized Optional<Payment> findForUpdate(UUID tripId) {
        return find(tripId);
    }

    @Override
    public synchronized Optional<Payment> find(UUID tripId) {
        return Optional.ofNullable(rows.get(tripId)).map(Payment::restore);
    }

    @Override
    public synchronized boolean insert(Payment payment) {
        return rows.putIfAbsent(payment.tripId(), payment.snapshot()) == null;
    }

    @Override
    public synchronized void update(Payment payment) {
        Payment.Snapshot s = payment.snapshot();
        Payment.Snapshot current = rows.get(s.tripId());
        if (current == null || current.version() != s.version()) {
            throw new IllegalStateException("concurrent modification of " + s.tripId());
        }
        rows.put(s.tripId(), withVersion(s, s.version() + 1));
    }

    @Override
    public synchronized List<Payment> claimDue(Instant now, UUID owner, Duration lease, int limit) {
        List<Payment> claimed = new ArrayList<>();
        for (Payment.Snapshot s : List.copyOf(rows.values())) {
            boolean due = s.nextAttemptAt() != null && !s.nextAttemptAt().isAfter(now);
            boolean free = s.leaseUntil() == null || s.leaseUntil().isBefore(now);
            if (due && free && claimed.size() < limit) {
                Payment p = Payment.restore(s);
                p.lease(owner, now.plus(lease));
                Payment.Snapshot leased = withVersion(p.snapshot(), s.version() + 1);
                rows.put(s.tripId(), leased);
                claimed.add(Payment.restore(leased));
            }
        }
        return claimed;
    }

    @Override
    public synchronized long countOverdue(Instant cutoff) {
        return rows.values().stream().filter(s -> s.nextAttemptAt() != null && s.nextAttemptAt().isBefore(cutoff)).count();
    }

    @Override
    public synchronized void recordAttempt(UUID tripId, Step step, PspResponse response, Instant at) {
        attempts.add(tripId + " " + step.kind() + " " + step.operation() + " -> " + response.getClass().getSimpleName());
    }

    @Override
    public synchronized boolean markProcessed(UUID eventId, Instant at) {
        return processed.add(eventId);
    }

    synchronized List<Payment> all() {
        return rows.values().stream().map(Payment::restore).toList();
    }

    private static Payment.Snapshot withVersion(Payment.Snapshot s, long version) {
        return new Payment.Snapshot(s.tripId(), s.riderId(), s.currency(), s.estimate(), s.authAmount(), s.createdAt(), version,
                s.status(), s.authorizationId(), s.intent(), s.intentAmount(), s.capturedAmount(), s.shortfall(), s.pendingOp(),
                s.outcomeUnknown(), s.attempts(), s.nextAttemptAt(), s.leaseOwner(), s.leaseUntil(), s.failureReason(), s.updatedAt());
    }
}
