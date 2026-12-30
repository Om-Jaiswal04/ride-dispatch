package com.ridedispatch.loadtests;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.pace;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.core.CoreDsl.slo;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;
import static io.gatling.javaapi.http.HttpDsl.ws;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Session;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import java.time.Duration;

/**
 * Location ingest at scale: N drivers (accounts from {@link AccountsSimulation}) log in over {@code ramp}, go online
 * and stream a location ping every {@code pace} over the driver WebSocket; the run ends at {@code duration}.
 *
 * <p>Downstream load is pings/s = drivers / pace. The realtime-gateway drops pings closer than 1 s on one connection,
 * so pace defaults to 1.05 s: 13,125 drivers produce 12.5k pings/s, the same Kafka and Redis load as a 50k-driver
 * fleet pinging every 4 s (with a quarter of the sockets).
 */
public final class DriverPingSimulation extends Simulation {

    private final int drivers = LoadParameters.integer("drivers", 1_000);
    private final int firstIndex = LoadParameters.integer("firstIndex", 0);
    private final Duration ramp = LoadParameters.seconds("ramp", 120);
    private final Duration duration = LoadParameters.seconds("duration", 300);
    private final Duration pace = LoadParameters.millis("pace", 1_050);

    private final HttpProtocolBuilder protocol = http
            .baseUrl(LoadParameters.baseUrl())
            .wsBaseUrl(LoadParameters.wsUrl())
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .shareConnections();

    private final ScenarioBuilder scenario = scenario("driver streaming pings")
            .feed(Accounts.drivers(firstIndex))
            .exec(Accounts.login())
            .exec(http("go online").put("/api/v1/drivers/me/availability")
                    .header("Authorization", "Bearer #{token}")
                    .body(StringBody(s -> "{\"status\":\"AVAILABLE\",\"location\":{\"lat\":%.6f,\"lng\":%.6f}}"
                            .formatted(s.getDouble("lat"), s.getDouble("lng"))))
                    .check(status().is(200)))
            .exec(ws("connect").connect("/ws/driver").header("Authorization", "Bearer #{token}"))
            .during(duration).on(
                    pace(pace).exec(DriverPingSimulation::move).exec(ws("ping").sendText(DriverPingSimulation::ping)));

    private static Session move(Session session) {
        return session.set("lat", Area.step(session.getDouble("lat"), Area.MIN_LAT, Area.MAX_LAT))
                .set("lng", Area.step(session.getDouble("lng"), Area.MIN_LNG, Area.MAX_LNG));
    }

    private static String ping(Session session) {
        return "{\"type\":\"LOC\",\"lat\":%.6f,\"lng\":%.6f,\"heading\":90.0,\"speed\":8.0,\"ts\":%d}"
                .formatted(session.getDouble("lat"), session.getDouble("lng"), System.currentTimeMillis());
    }

    {
        double usersPerSecond = (double) drivers / Math.max(1, ramp.toSeconds());
        setUp(scenario.injectOpen(constantUsersPerSec(usersPerSecond).during(ramp)))
                .protocols(protocol)
                .maxDuration(duration)   // everyone stops together; the steady window is [ramp, duration]
                .slos(slo.requests().errorRatio().lt(1.0));   // percent
    }
}
