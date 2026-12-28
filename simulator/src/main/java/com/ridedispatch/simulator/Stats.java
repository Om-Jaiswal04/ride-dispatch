package com.ridedispatch.simulator;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

final class Stats {
    final AtomicInteger online = new AtomicInteger();
    final AtomicInteger connected = new AtomicInteger();
    final AtomicLong pingsSent = new AtomicLong();
    final AtomicLong reconnects = new AtomicLong();
    final AtomicLong tokenRefreshes = new AtomicLong();
    final AtomicLong errors = new AtomicLong();
    final AtomicLong offersReceived = new AtomicLong();
    final AtomicLong offersAccepted = new AtomicLong();
    final AtomicLong offersDeclined = new AtomicLong();
    final AtomicLong acceptsTooLate = new AtomicLong();
    final AtomicLong ridesRequested = new AtomicLong();
    final AtomicLong ridesAssigned = new AtomicLong();
    final AtomicLong ridesNoDriver = new AtomicLong();
    final AtomicLong ridesCancelled = new AtomicLong();
    final java.util.Queue<Long> assignMillis = new java.util.concurrent.ConcurrentLinkedQueue<>();

    String line() {
        return "online=" + online.get() + " connected=" + connected.get() + " pings=" + pingsSent.get()
                + " reconnects=" + reconnects.get() + " refreshes=" + tokenRefreshes.get() + " errors=" + errors.get()
                + " | offers=" + offersReceived.get() + " accepted=" + offersAccepted.get() + " declined=" + offersDeclined.get()
                + " tooLate=" + acceptsTooLate.get()
                + " | rides=" + ridesRequested.get() + " assigned=" + ridesAssigned.get() + " noDriver=" + ridesNoDriver.get()
                + " cancelled=" + ridesCancelled.get();
    }

    /** Request → DRIVER_ASSIGNED as seen by riders (includes polling granularity). */
    String assignLatency() {
        long[] sorted = assignMillis.stream().mapToLong(Long::longValue).sorted().toArray();
        if (sorted.length == 0) {
            return "no assignments";
        }
        return String.format("time-to-assign over %d rides: p50=%d ms p95=%d ms p99=%d ms max=%d ms", sorted.length,
                sorted[(int) (sorted.length * 0.50)], sorted[(int) Math.min(sorted.length - 1, sorted.length * 0.95)],
                sorted[(int) Math.min(sorted.length - 1, sorted.length * 0.99)], sorted[sorted.length - 1]);
    }
}
