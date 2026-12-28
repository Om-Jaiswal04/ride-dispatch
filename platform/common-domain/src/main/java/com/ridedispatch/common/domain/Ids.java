package com.ridedispatch.common.domain;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;

/**
 * Generates RFC 9562 version-7 UUIDs: 48-bit Unix epoch milliseconds followed by random bits.
 *
 * <p>Why v7 rather than {@link UUID#randomUUID()} (v4): ids are time-ordered, so B-tree primary-key inserts are
 * append-mostly (good page locality, little index fragmentation), and ids sort by creation time. Ordering is
 * guaranteed across milliseconds; ids created within the same millisecond are unique but not ordered.
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long MAX_TIMESTAMP = (1L << 48) - 1;

    private Ids() {
    }

    public static UUID newId() {
        return newId(Clock.systemUTC());
    }

    public static UUID newId(Clock clock) {
        return uuidV7(clock.millis(), RANDOM.nextLong(), RANDOM.nextLong());
    }

    /** Extracts the embedded Unix epoch milliseconds from a version-7 UUID. */
    public static long epochMillis(UUID id) {
        if (id.version() != 7) {
            throw new IllegalArgumentException("not a version-7 UUID: " + id);
        }
        return id.getMostSignificantBits() >>> 16;
    }

    static UUID uuidV7(long epochMillis, long randA, long randB) {
        if (epochMillis < 0 || epochMillis > MAX_TIMESTAMP) {
            throw new IllegalArgumentException("timestamp out of 48-bit range: " + epochMillis);
        }
        long msb = (epochMillis << 16)          // unix_ts_ms: 48 bits
                | (0x7L << 12)                   // ver: 4 bits
                | (randA & 0xFFFL);              // rand_a: 12 bits
        long lsb = (0b10L << 62)                 // var: 2 bits
                | (randB & 0x3FFF_FFFF_FFFF_FFFFL); // rand_b: 62 bits
        return new UUID(msb, lsb);
    }
}
