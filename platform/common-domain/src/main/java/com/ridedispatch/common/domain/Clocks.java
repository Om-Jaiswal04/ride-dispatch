package com.ridedispatch.common.domain;

import java.time.Clock;
import java.time.Duration;

/** Clock factories. */
public final class Clocks {

    /** PostgreSQL {@code timestamptz} resolution. */
    public static final Duration DATABASE_PRECISION = Duration.ofNanos(1_000);

    private Clocks() {
    }

    /**
     * UTC clock ticking in whole microseconds. The JDK clock has nanosecond resolution but PostgreSQL stores
     * microseconds (and the JDBC driver rounds), so an instant computed from a nanosecond clock is not equal to the
     * same instant read back from the database — expiry boundaries and equality checks then misbehave by up to
     * half a microsecond. Use this as every service's application {@link Clock}.
     */
    public static Clock microsecondUtc() {
        return Clock.tick(Clock.systemUTC(), DATABASE_PRECISION);
    }
}
