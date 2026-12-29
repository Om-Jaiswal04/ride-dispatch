package com.ridedispatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.test.MutableClock;
import com.ridedispatch.mockpsp.Faults;
import com.ridedispatch.mockpsp.PspLedger;
import com.ridedispatch.payment.domain.Payment;
import com.ridedispatch.payment.domain.PaymentEvent;
import com.ridedispatch.payment.domain.PaymentStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * The saga against the mock provider's real ledger, under random trips, provider faults (errors before processing,
 * success followed by a timeout, declines), worker crashes after the provider answered, and event redelivery.
 * After everything settles, the provider's own books must show: at most one hold per trip, at most one capture per
 * hold, exactly the right amount captured for every charged trip, every other hold released.
 */
class PaymentSagaProperties {

    enum Outcome { COMPLETED, COMPLETED_ABOVE_HOLD, CANCELLED_WITH_FEE, CANCELLED, NO_DRIVER }

    record TripPlan(Outcome outcome, int estimate, boolean outcomeBeforeFirstRound, int deliveries) {
    }

    record Scenario(List<TripPlan> trips, List<PspLedger.Scripted> faults, Set<Integer> crashAfterCall) {
    }

    @Provide
    Arbitrary<Scenario> scenarios() {
        Arbitrary<TripPlan> trip = Combinators.combine(Arbitraries.of(Outcome.class), Arbitraries.integers().between(60, 600),
                Arbitraries.of(true, false), Arbitraries.integers().between(1, 3)).as(TripPlan::new);
        return Combinators.combine(trip.list().ofMinSize(1).ofMaxSize(5),
                Arbitraries.of(PspLedger.Scripted.class).list().ofMaxSize(7),
                Arbitraries.integers().between(0, 12).set().ofMaxSize(3)).as(Scenario::new);
    }

    @Property(tries = 400)
    void moneyIsNeverDoubleChargedLostOrLeftHeld(@ForAll("scenarios") Scenario scenario) {
        PspLedger ledger = new PspLedger(1);
        ledger.setFaults(new Faults(0, 0, 0, 0, 1));   // scripted faults only; any delay = the client timed out
        ledger.script(scenario.faults());
        InMemoryPayments db = new InMemoryPayments();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
        Map<UUID, List<PaymentEvent>> published = new ConcurrentHashMap<>();
        PaymentEventPublisher events = (p, list, at) -> published.computeIfAbsent(p.tripId(), id -> new CopyOnWriteArrayList<>()).addAll(list);
        PaymentIntents intents = new PaymentIntents(db, events, db, clock);
        PaymentProcessor processor = new PaymentProcessor(db, new LedgerPspClient(ledger), events, db, clock, Duration.ofSeconds(30), 50, 4);
        AtomicInteger calls = new AtomicInteger();
        processor.beforeRecording(id -> {
            if (scenario.crashAfterCall().contains(calls.getAndIncrement())) {
                throw new IllegalStateException("worker crashed after the provider answered");
            }
        });

        List<UUID> trips = new ArrayList<>();
        List<Runnable> lateOutcomes = new ArrayList<>();
        for (TripPlan plan : scenario.trips()) {
            UUID trip = UUID.randomUUID();
            UUID rider = UUID.randomUUID();
            trips.add(trip);
            UUID requested = UUID.randomUUID();
            for (int i = 0; i < plan.deliveries(); i++) {
                intents.rideRequested(requested, trip, rider, inr(plan.estimate()));
            }
            Runnable outcome = outcome(intents, plan, trip, rider);
            if (plan.outcomeBeforeFirstRound()) {
                outcome.run();
            } else {
                lateOutcomes.add(outcome);
            }
        }
        processor.runOnce();
        lateOutcomes.forEach(Runnable::run);
        for (int round = 0; round < 300 && !settled(db); round++) {
            processor.runOnce();
            clock.advance(Duration.ofSeconds(31));   // past any backoff step and any crashed worker's lease
        }

        assertThat(settled(db)).as("every payment settles").isTrue();
        Map<String, List<PspLedger.Authorization>> holds = ledger.authorizations().stream()
                .collect(Collectors.groupingBy(PspLedger.Authorization::reference));
        for (int i = 0; i < trips.size(); i++) {
            UUID trip = trips.get(i);
            TripPlan plan = scenario.trips().get(i);
            Payment payment = db.find(trip).orElseThrow();
            List<PspLedger.Authorization> tripHolds = holds.getOrDefault(trip.toString(), List.of());
            List<PaymentEvent> tripEvents = published.getOrDefault(trip, List.of());

            assertThat(tripHolds).as("at most one hold per trip").hasSizeLessThanOrEqualTo(1);
            tripHolds.forEach(h -> assertThat(h.captureExecutions()).as("at most one capture").isLessThanOrEqualTo(1));
            assertThat(payment.status()).as("no give-ups with fewer than 8 consecutive failures")
                    .isIn(PaymentStatus.CAPTURED, PaymentStatus.VOIDED, PaymentStatus.DECLINED);
            assertThat(tripEvents.stream().filter(e -> !(e instanceof PaymentEvent.Authorized)).count())
                    .as("exactly one final event").isEqualTo(1);
            assertThat(tripEvents.stream().filter(e -> e instanceof PaymentEvent.Authorized).count()).isLessThanOrEqualTo(1);

            switch (payment.status()) {
                case DECLINED -> assertThat(tripHolds).as("a declined trip holds nothing").isEmpty();
                case CAPTURED -> {
                    BigDecimal expected = charge(plan).min(payment.authAmount());
                    assertThat(payment.capturedAmount()).isEqualByComparingTo(expected);
                    assertThat(tripHolds).singleElement().satisfies(h -> {
                        assertThat(h.status()).isEqualTo(PspLedger.AuthStatus.CAPTURED);
                        assertThat(h.captured()).as("the provider charged exactly that").isEqualByComparingTo(expected);
                    });
                    assertThat(plan.outcome()).isIn(Outcome.COMPLETED, Outcome.COMPLETED_ABOVE_HOLD, Outcome.CANCELLED_WITH_FEE);
                }
                case VOIDED -> {
                    assertThat(plan.outcome()).isIn(Outcome.CANCELLED, Outcome.NO_DRIVER);
                    tripHolds.forEach(h -> assertThat(h.status()).as("released").isEqualTo(PspLedger.AuthStatus.VOIDED));
                }
                default -> throw new AssertionError("unexpected " + payment.status());
            }
            if (plan.outcome() != Outcome.CANCELLED && plan.outcome() != Outcome.NO_DRIVER) {
                assertThat(payment.status()).as("charged unless declined").isIn(PaymentStatus.CAPTURED, PaymentStatus.DECLINED);
            }
        }
    }

    private static boolean settled(InMemoryPayments db) {
        return db.all().stream().allMatch(p -> p.nextAttemptAt() == null);
    }

    private static Runnable outcome(PaymentIntents intents, TripPlan plan, UUID trip, UUID rider) {
        UUID event = UUID.randomUUID();
        return () -> {
            for (int i = 0; i < plan.deliveries(); i++) {
                switch (plan.outcome()) {
                    case COMPLETED, COMPLETED_ABOVE_HOLD -> intents.rideCompleted(event, trip, rider, Money.of(charge(plan), java.util.Currency.getInstance("INR")));
                    case CANCELLED_WITH_FEE -> intents.rideCancelled(event, trip, rider, inr(50));
                    case CANCELLED -> intents.rideCancelled(event, trip, rider, null);
                    case NO_DRIVER -> intents.noDriverFound(event, trip);
                }
            }
        };
    }

    private static BigDecimal charge(TripPlan plan) {
        return switch (plan.outcome()) {
            case COMPLETED -> BigDecimal.valueOf(plan.estimate()).multiply(new BigDecimal("0.95")).setScale(2, java.math.RoundingMode.HALF_UP);
            case COMPLETED_ABOVE_HOLD -> BigDecimal.valueOf(plan.estimate()).multiply(new BigDecimal("1.60")).setScale(2, java.math.RoundingMode.HALF_UP);
            case CANCELLED_WITH_FEE -> new BigDecimal("50.00");
            default -> BigDecimal.ZERO;
        };
    }

    private static Money inr(int amount) {
        return Money.of(BigDecimal.valueOf(amount), java.util.Currency.getInstance("INR"));
    }
}
