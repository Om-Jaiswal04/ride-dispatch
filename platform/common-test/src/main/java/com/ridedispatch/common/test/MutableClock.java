package com.ridedispatch.common.test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A thread-safe {@link Clock} that tests can move forward, so time-based rules (token expiry, timeouts) are tested
 * deterministically instead of with {@code Thread.sleep}. Register it as the application's {@code Clock} bean.
 *
 * <p>Like the production clock ({@code Clocks.microsecondUtc()}) it only ever holds whole microseconds — the
 * database's precision — so instants round-trip through PostgreSQL unchanged.
 */
public final class MutableClock extends Clock {

    private final AtomicReference<Instant> now;
    private final ZoneId zone;

    public MutableClock(Instant start) {
        this(new AtomicReference<>(truncate(start)), ZoneOffset.UTC);
    }

    private MutableClock(AtomicReference<Instant> now, ZoneId zone) {
        this.now = now;
        this.zone = zone;
    }

    public static MutableClock startingNow() {
        return new MutableClock(Instant.now());
    }

    /** Jumps to an absolute instant — for test setup, e.g. resetting a shared clock to real time per test. */
    public void set(Instant instant) {
        now.set(truncate(instant));
    }

    public void advance(Duration duration) {
        if (duration.isNegative()) {
            throw new IllegalArgumentException("time only moves forward: " + duration);
        }
        now.updateAndGet(t -> truncate(t.plus(duration)));
    }

    private static Instant truncate(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MICROS);
    }

    @Override
    public Instant instant() {
        return now.get();
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    /** Shares the same underlying time, so advancing either clock advances both. */
    @Override
    public Clock withZone(ZoneId newZone) {
        return new MutableClock(now, newZone);
    }
}
