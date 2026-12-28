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

    String line() {
        return "online=" + online.get() + " connected=" + connected.get() + " pings=" + pingsSent.get()
                + " reconnects=" + reconnects.get() + " refreshes=" + tokenRefreshes.get() + " errors=" + errors.get();
    }
}
