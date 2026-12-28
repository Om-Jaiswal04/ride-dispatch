package com.ridedispatch.realtime;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

@Component
class RealtimeMetrics {

    final AtomicInteger connections = new AtomicInteger();
    final Counter published;
    final Counter throttled;
    final Counter invalid;
    final Counter dropped;

    RealtimeMetrics(MeterRegistry meters) {
        Gauge.builder("rd.ws.connections", connections, AtomicInteger::get)
                .description("Open driver WebSocket connections on this node").register(meters);
        this.published = pings(meters, "published");
        this.throttled = pings(meters, "throttled");
        this.invalid = pings(meters, "invalid");
        this.dropped = pings(meters, "dropped");
    }

    private static Counter pings(MeterRegistry meters, String outcome) {
        return Counter.builder("rd.ws.pings").tag("outcome", outcome)
                .description("Driver pings received over WebSocket, by outcome").register(meters);
    }
}
