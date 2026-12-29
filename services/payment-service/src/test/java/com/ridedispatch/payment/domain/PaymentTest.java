package com.ridedispatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.ridedispatch.common.domain.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentTest {

    private static final Instant T0 = Instant.parse("2026-12-29T10:00:00Z");
    private final UUID trip = UUID.randomUUID();
    private final UUID rider = UUID.randomUUID();

    private Payment opened(String estimate) {
        return Payment.open(trip, rider, Money.of(estimate, "INR"), T0);
    }

    private static PspResponse authorized() {
        return new PspResponse.Succeeded("auth_1", null);
    }

    private Payment authorizedPayment(String estimate) {
        Payment p = opened(estimate);
        p.apply(p.plan(T0), authorized(), T0);
        p.drainEvents();
        return p;
    }

    @Test
    void holdsTheEstimatePlusTwentyPercentRoundedUp() {
        Payment p = opened("100.01");
        assertThat(p.authAmount()).isEqualByComparingTo("120.02");   // 120.012 -> up
        Step step = p.plan(T0);
        assertThat(step).isEqualTo(new Step(Step.Kind.EXECUTE, PspOperation.AUTHORIZE, new BigDecimal("120.02")));
        assertThat(p.outcomeUnknown()).as("in flight before the call").isTrue();
    }

    @Test
    void happyPathAuthorizesThenCapturesTheFinalFare() {
        Payment p = authorizedPayment("100.00");
        assertThat(p.status()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(p.plan(T0).needsProvider()).as("waits for the trip").isFalse();
        assertThat(p.nextAttemptAt()).isNull();

        p.requestCapture(Money.of("95.50", "INR"), T0.plusSeconds(600));
        assertThat(p.nextAttemptAt()).isEqualTo(T0.plusSeconds(600));
        Step capture = p.plan(T0.plusSeconds(600));
        assertThat(capture.operation()).isEqualTo(PspOperation.CAPTURE);
        assertThat(capture.amount()).isEqualByComparingTo("95.50");
        p.apply(capture, new PspResponse.Succeeded(null, new BigDecimal("95.50")), T0.plusSeconds(601));

        assertThat(p.status()).isEqualTo(PaymentStatus.CAPTURED);
        assertThat(p.capturedAmount()).isEqualByComparingTo("95.50");
        assertThat(p.drainEvents()).containsExactly(new PaymentEvent.Captured(new BigDecimal("95.50"), null));
        assertThat(p.plan(T0.plusSeconds(700)).needsProvider()).isFalse();
    }

    @Test
    void aFinalFareAboveTheHoldCapturesTheHoldAndRecordsTheShortfall() {
        Payment p = authorizedPayment("100.00");   // hold 120.00
        p.requestCapture(Money.of("150.00", "INR"), T0);
        Step capture = p.plan(T0);
        assertThat(capture.amount()).isEqualByComparingTo("120.00");
        p.apply(capture, new PspResponse.Succeeded(null, new BigDecimal("120.00")), T0);
        assertThat(p.shortfall()).isEqualByComparingTo("30.00");
    }

    @Test
    void aTimeoutIsReconciledNeverRetriedBlindly() {
        Payment p = opened("100.00");
        Step auth = p.plan(T0);
        p.apply(auth, new PspResponse.Unknown("timeout"), T0);
        assertThat(p.outcomeUnknown()).isTrue();
        assertThat(p.nextAttemptAt()).isEqualTo(T0.plusSeconds(1));

        Step next = p.plan(T0.plusSeconds(1));
        assertThat(next.kind()).isEqualTo(Step.Kind.RECONCILE);
        assertThat(next.operation()).isEqualTo(PspOperation.AUTHORIZE);
        p.apply(next, authorized(), T0.plusSeconds(1));   // the lookup found it
        assertThat(p.status()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(p.outcomeUnknown()).isFalse();
    }

    @Test
    void anOperationTheProviderNeverSawIsRetriedAtOnce() {
        Payment p = opened("100.00");
        p.apply(p.plan(T0), new PspResponse.Unknown("timeout"), T0);
        Step reconcile = p.plan(T0.plusSeconds(1));
        p.apply(reconcile, new PspResponse.NeverSeen(), T0.plusSeconds(1));
        assertThat(p.outcomeUnknown()).isFalse();
        assertThat(p.nextAttemptAt()).isEqualTo(T0.plusSeconds(1));
        assertThat(p.plan(T0.plusSeconds(1)).kind()).isEqualTo(Step.Kind.EXECUTE);
    }

    @Test
    void unknownOutcomesAreNeverGivenUpButCertainFailuresAre() {
        Payment unknown = opened("100.00");
        Instant now = T0;
        for (int i = 0; i < 50; i++) {
            unknown.apply(unknown.plan(now), new PspResponse.Unknown("timeout"), now);
            now = now.plus(Duration.ofMinutes(1));
        }
        assertThat(unknown.status()).isEqualTo(PaymentStatus.AUTH_PENDING);
        assertThat(unknown.nextAttemptAt()).as("capped backoff").isEqualTo(now.minus(Duration.ofMinutes(1)).plusSeconds(30));

        Payment unavailable = opened("100.00");
        now = T0;
        for (int i = 0; i < Payment.MAX_ATTEMPTS; i++) {
            unavailable.apply(unavailable.plan(now), new PspResponse.NotExecuted("503"), now);
            now = now.plus(Duration.ofMinutes(1));
        }
        assertThat(unavailable.status()).isEqualTo(PaymentStatus.AUTH_FAILED);
        assertThat(unavailable.drainEvents()).containsExactly(new PaymentEvent.Failed(PspOperation.AUTHORIZE, "provider_unavailable"));
    }

    @Test
    void aDeclineIsFinal() {
        Payment p = opened("100.00");
        p.apply(p.plan(T0), new PspResponse.Declined("insufficient_funds"), T0);
        assertThat(p.status()).isEqualTo(PaymentStatus.DECLINED);
        assertThat(p.drainEvents()).containsExactly(new PaymentEvent.Failed(PspOperation.AUTHORIZE, "insufficient_funds"));
        p.requestCapture(Money.of("50.00", "INR"), T0);
        assertThat(p.plan(T0).needsProvider()).as("nothing to capture from").isFalse();
    }

    @Test
    void cancellingBeforeAnythingWasHeldNeedsNoProviderCall() {
        Payment p = opened("100.00");
        p.requestVoid(T0);
        assertThat(p.plan(T0).needsProvider()).isFalse();
        assertThat(p.status()).isEqualTo(PaymentStatus.VOIDED);
        assertThat(p.drainEvents()).containsExactly(new PaymentEvent.Voided());
    }

    @Test
    void cancellingWhileTheHoldIsInDoubtResolvesItFirst() {
        Payment p = opened("100.00");
        Step auth = p.plan(T0);
        p.apply(auth, new PspResponse.Unknown("timeout"), T0);
        p.requestVoid(T0);
        Step reconcile = p.plan(T0.plusSeconds(1));
        assertThat(reconcile.kind()).as("must learn whether money is held").isEqualTo(Step.Kind.RECONCILE);
        p.apply(reconcile, authorized(), T0.plusSeconds(1));
        assertThat(p.plan(T0.plusSeconds(1)).operation()).as("then release it").isEqualTo(PspOperation.VOID);
    }

    @Test
    void theFirstTripOutcomeWins() {
        Payment p = authorizedPayment("100.00");
        p.requestVoid(T0);
        p.requestCapture(Money.of("80.00", "INR"), T0);
        assertThat(p.intent()).isEqualTo(Intent.VOID);
        Payment zeroFee = authorizedPayment("100.00");
        zeroFee.requestCapture(Money.of("0.00", "INR"), T0);
        assertThat(zeroFee.intent()).as("nothing to charge = release").isEqualTo(Intent.VOID);
    }

    @Test
    void resultsMustMatchTheOperationInFlight() {
        Payment p = authorizedPayment("100.00");
        assertThatIllegalStateException().isThrownBy(() ->
                p.apply(new Step(Step.Kind.EXECUTE, PspOperation.CAPTURE, BigDecimal.TEN), authorized(), T0));
    }

    @Test
    void backoffDoublesUpToThirtySeconds() {
        assertThat(Payment.backoff(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(Payment.backoff(3)).isEqualTo(Duration.ofSeconds(4));
        assertThat(Payment.backoff(6)).isEqualTo(Duration.ofSeconds(30));
        assertThat(Payment.backoff(60)).isEqualTo(Duration.ofSeconds(30));
    }
}
