package com.ridedispatch.payment.domain;

import com.ridedispatch.common.domain.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One trip's payment: a hold at request time, then a capture (completion, or a late-cancellation fee) or a void.
 * A pure state machine — workers call {@link #plan} to learn what to do and {@link #apply} with what the provider said.
 *
 * <p>Money safety rests on three rules:
 * <ol>
 *   <li>every provider operation uses a deterministic idempotency key ({@link PspOperation#idempotencyKey}), so
 *       repeating it can never repeat its effect;</li>
 *   <li>{@link #plan} marks the operation <em>in flight</em> ({@code outcomeUnknown}) before the call; if the worker
 *       dies or the call times out, the next step is {@code RECONCILE} — look the key up — never a blind guess;</li>
 *   <li>an operation is given up only after attempts that certainly did not execute; an unknown outcome is
 *       reconciled until it is known.</li>
 * </ol>
 * Not thread-safe; persistence serializes access (row lock + lease).
 */
public final class Payment {

    /** The hold covers the estimate plus this margin (longer routes, waiting time). */
    public static final BigDecimal AUTH_BUFFER = new BigDecimal("1.20");
    /** Attempts that certainly did not execute (503, connection refused) before an operation is given up. */
    public static final int MAX_ATTEMPTS = 8;
    static final Duration BASE_BACKOFF = Duration.ofSeconds(1);
    static final Duration MAX_BACKOFF = Duration.ofSeconds(30);

    private final UUID tripId;
    private final UUID riderId;
    private final Currency currency;
    private final BigDecimal estimate;
    private final BigDecimal authAmount;
    private final Instant createdAt;
    private final long version;

    private PaymentStatus status;
    private @Nullable String authorizationId;
    private Intent intent;
    private @Nullable BigDecimal intentAmount;
    private @Nullable BigDecimal capturedAmount;
    private @Nullable BigDecimal shortfall;
    private @Nullable PspOperation pendingOp;
    private boolean outcomeUnknown;
    private int attempts;
    private @Nullable Instant nextAttemptAt;
    private @Nullable UUID leaseOwner;
    private @Nullable Instant leaseUntil;
    private @Nullable String failureReason;
    private Instant updatedAt;
    private final List<PaymentEvent> events = new ArrayList<>();

    private Payment(Snapshot s) {
        this.tripId = Objects.requireNonNull(s.tripId());
        this.riderId = Objects.requireNonNull(s.riderId());
        this.currency = Objects.requireNonNull(s.currency());
        this.estimate = Objects.requireNonNull(s.estimate());
        this.authAmount = Objects.requireNonNull(s.authAmount());
        this.createdAt = Objects.requireNonNull(s.createdAt());
        this.version = s.version();
        this.status = Objects.requireNonNull(s.status());
        this.authorizationId = s.authorizationId();
        this.intent = Objects.requireNonNull(s.intent());
        this.intentAmount = s.intentAmount();
        this.capturedAmount = s.capturedAmount();
        this.shortfall = s.shortfall();
        this.pendingOp = s.pendingOp();
        this.outcomeUnknown = s.outcomeUnknown();
        this.attempts = s.attempts();
        this.nextAttemptAt = s.nextAttemptAt();
        this.leaseOwner = s.leaseOwner();
        this.leaseUntil = s.leaseUntil();
        this.failureReason = s.failureReason();
        this.updatedAt = Objects.requireNonNull(s.updatedAt());
        checkInvariants();
    }

    /** A ride was requested: hold {@code estimate × 1.20}, due now. */
    public static Payment open(UUID tripId, UUID riderId, Money estimate, Instant now) {
        if (estimate.isNegative() || estimate.isZero()) {
            throw new IllegalArgumentException("estimate must be positive");
        }
        int scale = estimate.currency().getDefaultFractionDigits();
        BigDecimal hold = estimate.amount().multiply(AUTH_BUFFER).setScale(scale, RoundingMode.UP);
        return new Payment(new Snapshot(tripId, riderId, estimate.currency(), estimate.amount(), hold, now, 0,
                PaymentStatus.AUTH_PENDING, null, Intent.NONE, null, null, null, null, false, 0, now, null, null, null, now));
    }

    public static Payment restore(Snapshot snapshot) {
        return new Payment(snapshot);
    }

    // ------------------------------------------------------------------ trip outcomes

    /** Charge {@code amount} (final fare or cancellation fee). The first trip outcome wins; later ones are ignored. */
    public void requestCapture(Money amount, Instant now) {
        if (intent != Intent.NONE) {
            return;
        }
        if (!amount.currency().equals(currency)) {
            throw new IllegalArgumentException("capture in " + amount.currency() + " for a payment in " + currency);
        }
        if (amount.isNegative() || amount.isZero()) {
            requestVoid(now);
            return;
        }
        intent = Intent.CAPTURE;
        intentAmount = amount.amount();
        dueNow(now);
    }

    /** Release the hold (cancelled without fee, no driver found). */
    public void requestVoid(Instant now) {
        if (intent != Intent.NONE) {
            return;
        }
        intent = Intent.VOID;
        dueNow(now);
    }

    private void dueNow(Instant now) {
        if (!status.isTerminal() && (nextAttemptAt == null || nextAttemptAt.isAfter(now))) {
            nextAttemptAt = now;
        }
        updatedAt = now;
        checkInvariants();
    }

    // ------------------------------------------------------------------ worker protocol

    /**
     * The next step, under a lease. An EXECUTE step is recorded as in flight before it is returned, so a crash during
     * the call leaves a RECONCILE for whoever comes next. May finish the payment without the provider (voiding a hold
     * that was never placed).
     */
    public Step plan(Instant now) {
        updatedAt = now;
        if (status.isTerminal()) {
            nextAttemptAt = null;
            return Step.NONE;
        }
        if (outcomeUnknown) {
            return new Step(Step.Kind.RECONCILE, Objects.requireNonNull(pendingOp), amountFor(pendingOp));
        }
        PspOperation op;
        if (status == PaymentStatus.AUTH_PENDING) {
            if (intent == Intent.VOID) {
                // No attempt ever succeeded and none is in doubt: nothing is held, nothing to release.
                status = PaymentStatus.VOIDED;
                nextAttemptAt = null;
                events.add(new PaymentEvent.Voided());
                checkInvariants();
                return Step.NONE;
            }
            op = PspOperation.AUTHORIZE;
        } else if (intent == Intent.CAPTURE) {
            op = PspOperation.CAPTURE;
        } else if (intent == Intent.VOID) {
            op = PspOperation.VOID;
        } else {
            nextAttemptAt = null;   // authorized; waiting for the trip to end
            return Step.NONE;
        }
        pendingOp = op;
        outcomeUnknown = true;
        checkInvariants();
        return new Step(Step.Kind.EXECUTE, op, amountFor(op));
    }

    private @Nullable BigDecimal amountFor(PspOperation op) {
        return switch (op) {
            case AUTHORIZE -> authAmount;
            case CAPTURE -> Objects.requireNonNull(intentAmount).min(authAmount);
            case VOID -> null;
        };
    }

    /** Records the provider's answer to {@code step}. */
    public void apply(Step step, PspResponse response, Instant now) {
        PspOperation op = Objects.requireNonNull(step.operation(), "a provider step has an operation");
        if (op != pendingOp || status.isTerminal()) {
            throw new IllegalStateException("payment " + tripId + " is not waiting for " + op);
        }
        updatedAt = now;
        switch (response) {
            case PspResponse.Succeeded s -> succeeded(op, s, now);
            case PspResponse.Declined d -> {
                if (op == PspOperation.AUTHORIZE) {
                    finish(PaymentStatus.DECLINED, d.code());
                    events.add(new PaymentEvent.Failed(op, d.code()));
                } else {
                    fail(op, "unexpected_decline:" + d.code());
                }
            }
            case PspResponse.Rejected r -> fail(op, r.code());
            case PspResponse.NotExecuted n -> notExecuted(op, now, true);
            case PspResponse.NeverSeen n -> notExecuted(op, now, false);
            case PspResponse.Unknown u -> {
                outcomeUnknown = true;
                attempts++;
                nextAttemptAt = now.plus(backoff(attempts));
            }
        }
        checkInvariants();
    }

    private void succeeded(PspOperation op, PspResponse.Succeeded s, Instant now) {
        outcomeUnknown = false;
        pendingOp = null;
        attempts = 0;
        switch (op) {
            case AUTHORIZE -> {
                status = PaymentStatus.AUTHORIZED;
                authorizationId = Objects.requireNonNull(s.authorizationId(), "authorization id");
                events.add(new PaymentEvent.Authorized(authAmount));
                nextAttemptAt = intent == Intent.NONE ? null : now;
            }
            case CAPTURE -> {
                BigDecimal captured = s.amount() != null ? s.amount() : Objects.requireNonNull(amountFor(op));
                status = PaymentStatus.CAPTURED;
                capturedAmount = captured;
                BigDecimal missing = Objects.requireNonNull(intentAmount).subtract(captured);
                shortfall = missing.signum() > 0 ? missing : null;
                events.add(new PaymentEvent.Captured(captured, shortfall));
                nextAttemptAt = null;
            }
            case VOID -> {
                status = PaymentStatus.VOIDED;
                events.add(new PaymentEvent.Voided());
                nextAttemptAt = null;
            }
        }
    }

    private void notExecuted(PspOperation op, Instant now, boolean countsAsAttempt) {
        outcomeUnknown = false;
        pendingOp = null;
        if (countsAsAttempt) {
            attempts++;
        }
        if (attempts >= MAX_ATTEMPTS) {
            fail(op, "provider_unavailable");
        } else {
            nextAttemptAt = countsAsAttempt ? now.plus(backoff(attempts)) : now;
        }
    }

    private void fail(PspOperation op, String reason) {
        PaymentStatus failed = switch (op) {
            case AUTHORIZE -> PaymentStatus.AUTH_FAILED;
            case CAPTURE -> PaymentStatus.CAPTURE_FAILED;
            case VOID -> PaymentStatus.VOID_FAILED;
        };
        finish(failed, reason);
        events.add(new PaymentEvent.Failed(op, reason));
    }

    private void finish(PaymentStatus terminal, String reason) {
        status = terminal;
        failureReason = reason;
        outcomeUnknown = false;
        pendingOp = null;
        nextAttemptAt = null;
    }

    /** Exponential, capped: 1, 2, 4, 8, 16, 30, 30... seconds. */
    static Duration backoff(int attempt) {
        long seconds = BASE_BACKOFF.toSeconds() << Math.min(Math.max(attempt - 1, 0), 10);
        return Duration.ofSeconds(Math.min(seconds, MAX_BACKOFF.toSeconds()));
    }

    // ------------------------------------------------------------------ leases

    public void lease(UUID owner, Instant until) {
        leaseOwner = owner;
        leaseUntil = until;
    }

    public boolean isLeasedBy(UUID owner) {
        return owner.equals(leaseOwner);
    }

    public void releaseLease() {
        leaseOwner = null;
        leaseUntil = null;
    }

    /** Events since load, oldest first; the application publishes them in the same transaction. */
    public List<PaymentEvent> drainEvents() {
        List<PaymentEvent> drained = List.copyOf(events);
        events.clear();
        return drained;
    }

    private void checkInvariants() {
        require(authAmount.signum() > 0, "the hold is positive");
        require((status == PaymentStatus.CAPTURED) == (capturedAmount != null), "captured amount iff CAPTURED");
        require(capturedAmount == null || capturedAmount.compareTo(authAmount) <= 0, "never capture more than the hold");
        require(!outcomeUnknown || pendingOp != null, "an unknown outcome belongs to an operation");
        require(!status.isTerminal() || (!outcomeUnknown && nextAttemptAt == null), "terminal payments have nothing to do");
        require((status == PaymentStatus.AUTH_PENDING) || authorizationId != null || status == PaymentStatus.DECLINED
                || status == PaymentStatus.AUTH_FAILED || status == PaymentStatus.VOIDED, "a hold has a provider id");
        require((intent == Intent.CAPTURE) == (intentAmount != null), "capture intent carries an amount");
        require(attempts >= 0, "attempts are counted up");
    }

    private void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("payment " + tripId + " invariant violated: " + message);
        }
    }

    // ------------------------------------------------------------------ accessors

    public UUID tripId() { return tripId; }
    public UUID riderId() { return riderId; }
    public Currency currency() { return currency; }
    public BigDecimal authAmount() { return authAmount; }
    public PaymentStatus status() { return status; }
    public Intent intent() { return intent; }
    public @Nullable BigDecimal capturedAmount() { return capturedAmount; }
    public @Nullable BigDecimal shortfall() { return shortfall; }
    public @Nullable String authorizationId() { return authorizationId; }
    public boolean outcomeUnknown() { return outcomeUnknown; }
    public @Nullable Instant nextAttemptAt() { return nextAttemptAt; }
    public @Nullable String failureReason() { return failureReason; }
    public long version() { return version; }

    public Snapshot snapshot() {
        return new Snapshot(tripId, riderId, currency, estimate, authAmount, createdAt, version, status, authorizationId, intent,
                intentAmount, capturedAmount, shortfall, pendingOp, outcomeUnknown, attempts, nextAttemptAt, leaseOwner, leaseUntil,
                failureReason, updatedAt);
    }

    /** Full persistent state. */
    public record Snapshot(UUID tripId, UUID riderId, Currency currency, BigDecimal estimate, BigDecimal authAmount,
            Instant createdAt, long version, PaymentStatus status, @Nullable String authorizationId, Intent intent,
            @Nullable BigDecimal intentAmount, @Nullable BigDecimal capturedAmount, @Nullable BigDecimal shortfall,
            @Nullable PspOperation pendingOp, boolean outcomeUnknown, int attempts, @Nullable Instant nextAttemptAt,
            @Nullable UUID leaseOwner, @Nullable Instant leaseUntil, @Nullable String failureReason, Instant updatedAt) {
    }
}
