package com.ridedispatch.simulator;

/**
 * Per-entity seeds that are reproducible but independent.
 *
 * <p>{@code new Random(base + index)} is a trap: java.util.Random's first outputs for nearby seeds are almost equal
 * (seeds 0..5 all start near 0.4609). Before this class, every simulated rider waited the same "random" initial gap —
 * 100 STEADY riders requested within 5 s — and driver start latitudes covered only part of the area. Seeds are now
 * run through the SplitMix64 finalizer, which turns consecutive inputs into uncorrelated outputs.
 */
final class Seeds {

    /** Distinct streams for the same entity index, so a driver's walk and its jitter are independent too. */
    enum Stream { DRIVER_WALK, DRIVER_JITTER, RIDER }

    private Seeds() {
    }

    static long of(long runSeed, Stream stream, long index) {
        return mix(mix(mix(runSeed) + stream.ordinal()) + index);
    }

    /** SplitMix64 finalizer (Steele, Lea, Flood 2014). */
    static long mix(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
