package com.ridedispatch.payment.application;

import com.ridedispatch.payment.domain.Payment;
import com.ridedispatch.payment.domain.PspOperation;
import com.ridedispatch.payment.domain.PspResponse;
import com.ridedispatch.payment.domain.Step;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drives due payments with the provider. Three phases per payment, two short transactions, no transaction open
 * during a provider call:
 * <ol>
 *   <li><b>claim</b> (TX 1): lock due rows ({@code SKIP LOCKED}), lease them, {@link Payment#plan} each — an EXECUTE is
 *       recorded as in flight before the transaction commits;</li>
 *   <li><b>call</b> the provider with the operation's idempotency key (or look the key up to reconcile);</li>
 *   <li><b>record</b> (TX 2): re-read under lock, check the lease is still ours (else another worker took over after
 *       it expired — drop the result, it will reconcile), {@link Payment#apply}, publish events, release the lease.</li>
 * </ol>
 * A crash between 2 and 3 leaves the payment in flight; once the lease expires, the next worker reconciles.
 */
public class PaymentProcessor {

    private static final Logger log = LoggerFactory.getLogger(PaymentProcessor.class);

    private record Claim(UUID tripId, UUID customer, String authorizationId, Step step,
            java.util.Currency currency) {
    }

    private final PaymentRepository payments;
    private final PspClient psp;
    private final PaymentEventPublisher events;
    private final Transactions tx;
    private final Clock clock;
    private final Duration lease;
    private final int batch;
    private final UUID owner = UUID.randomUUID();
    private final Semaphore inFlight;
    /** Test hook: runs after the provider answered and before the result is recorded (simulates a crash). */
    private volatile Consumer<UUID> beforeRecording = id -> { };

    public PaymentProcessor(PaymentRepository payments, PspClient psp, PaymentEventPublisher events, Transactions tx, Clock clock,
            Duration lease, int batch, int maxConcurrentCalls) {
        if (lease.compareTo(Duration.ofSeconds(5)) < 0) {
            throw new IllegalArgumentException("the lease must outlast a provider call (>= 5 s)");
        }
        this.payments = payments;
        this.psp = psp;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.lease = lease;
        this.batch = batch;
        this.inFlight = new Semaphore(maxConcurrentCalls);
    }

    void beforeRecording(Consumer<UUID> hook) {
        this.beforeRecording = hook;
    }

    /** One claim → call → record round over up to {@code batch} due payments. Returns how many were handled. */
    public int runOnce() {
        Instant now = clock.instant();
        List<Claim> claims = tx.inTransaction(() -> {
            List<Claim> work = new ArrayList<>();
            for (Payment p : payments.claimDue(now, owner, lease, batch)) {
                Step step = p.plan(now);
                if (!step.needsProvider()) {
                    p.releaseLease();
                }
                payments.update(p);
                events.publish(p, p.drainEvents(), now);
                if (step.needsProvider()) {
                    work.add(new Claim(p.tripId(), p.riderId(), p.authorizationId() == null ? "" : p.authorizationId(), step,
                            p.currency()));
                }
            }
            return work;
        });
        if (claims.isEmpty()) {
            return 0;
        }
        try (ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (Claim claim : claims) {
                futures.add(calls.submit(() -> handle(claim)));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception e) {
                    log.warn("Payment step failed; it will be retried after the lease: {}", e.toString());
                }
            }
        }
        return claims.size();
    }

    private void handle(Claim claim) {
        PspResponse response;
        inFlight.acquireUninterruptibly();
        try {
            response = call(claim);
        } finally {
            inFlight.release();
        }
        beforeRecording.accept(claim.tripId());
        tx.inTransaction(() -> {
            Payment p = payments.findForUpdate(claim.tripId()).orElseThrow();
            if (!p.isLeasedBy(owner)) {
                log.info("Lease on payment {} was lost; dropping the result (the next worker reconciles)", claim.tripId());
                return null;
            }
            Instant now = clock.instant();
            payments.recordAttempt(claim.tripId(), claim.step(), response, now);
            p.apply(claim.step(), response, now);
            p.releaseLease();
            payments.update(p);
            events.publish(p, p.drainEvents(), now);
            return null;
        });
    }

    private PspResponse call(Claim claim) {
        PspOperation op = Objects.requireNonNull(claim.step().operation());
        String key = op.idempotencyKey(claim.tripId());
        try {
            if (claim.step().kind() == Step.Kind.RECONCILE) {
                return psp.lookup(key);
            }
            return switch (op) {
                case AUTHORIZE -> psp.authorize(key, claim.customer(), claim.tripId(), Objects.requireNonNull(claim.step().amount()),
                        claim.currency());
                case CAPTURE -> psp.capture(key, claim.authorizationId(), Objects.requireNonNull(claim.step().amount()));
                case VOID -> psp.voidAuthorization(key, claim.authorizationId());
            };
        } catch (RuntimeException e) {
            // An adapter bug or an unexpected failure: we cannot know whether the provider acted.
            return new PspResponse.Unknown(e.toString());
        }
    }
}
