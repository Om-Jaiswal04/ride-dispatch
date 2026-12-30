package com.ridedispatch.loadtests;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.jmesPath;
import static io.gatling.javaapi.core.CoreDsl.pace;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.core.CoreDsl.slo;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Session;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import java.time.Duration;
import java.util.UUID;

/**
 * Ride request throughput: a fixed pool of riders (accounts from {@link AccountsSimulation}), each logged in once,
 * loops quote → request → (wait {@code cancelAfter}) → cancel, one cycle per {@code pace}. Rides/s = riders / pace.
 * Cancelling inside the free window releases the driver and voids the payment hold, so the load is sustainable for
 * any duration.
 *
 * <p>Logging in once per rider keeps bcrypt (deliberately slow) out of the measured window; drivers come from the
 * simulator ({@code --rd.simulator.riders=0}), which accepts offers.
 */
public final class RideRequestSimulation extends Simulation {

    private final int riders = LoadParameters.integer("riders", 600);
    private final int firstIndex = LoadParameters.integer("firstIndex", 0);
    private final Duration ramp = LoadParameters.seconds("ramp", 60);
    private final Duration duration = LoadParameters.seconds("duration", 300);
    private final Duration pace = LoadParameters.millis("pace", 10_000);
    private final Duration cancelAfter = LoadParameters.millis("cancelAfter", 4_000);

    private final HttpProtocolBuilder protocol = http
            .baseUrl(LoadParameters.baseUrl())
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .shareConnections();

    private final ScenarioBuilder scenario = scenario("rider requesting rides")
            .feed(Accounts.riders(firstIndex))
            .exec(Accounts.login())
            .during(duration).on(pace(pace)
                    .exec(RideRequestSimulation::trip)
                    .exec(http("quote").post("/api/v1/quotes")
                            .header("Authorization", "Bearer #{token}")
                            .body(StringBody(s -> """
                                    {"pickup":{"lat":%.6f,"lng":%.6f},"dropoff":{"lat":%.6f,"lng":%.6f},"vehicleType":"ECONOMY"}"""
                                    .formatted(s.getDouble("pLat"), s.getDouble("pLng"), s.getDouble("dLat"), s.getDouble("dLng"))))
                            .check(status().is(200), jmesPath("quote").saveAs("quote")))
                    .exec(http("request ride").post("/api/v1/rides")
                            .header("Authorization", "Bearer #{token}")
                            .header("Idempotency-Key", "#{idempotencyKey}")
                            .body(StringBody("{\"quote\":\"#{quote}\"}"))
                            .check(status().is(202), jmesPath("id").saveAs("rideId")))
                    .pause(cancelAfter)
                    .exec(http("cancel ride").post("/api/v1/rides/#{rideId}/cancel")
                            .header("Authorization", "Bearer #{token}")
                            .body(StringBody("{\"reason\":\"load test\"}"))
                            .check(status().in(200, 409))));

    private static Session trip(Session session) {
        return session.set("pLat", Area.lat()).set("pLng", Area.lng())
                .set("dLat", Area.lat()).set("dLng", Area.lng())
                .set("idempotencyKey", UUID.randomUUID().toString());
    }

    {
        double usersPerSecond = (double) riders / Math.max(1, ramp.toSeconds());
        setUp(scenario.injectOpen(constantUsersPerSec(usersPerSecond).during(ramp)))
                .protocols(protocol)
                .maxDuration(duration)   // everyone stops together; the steady window is [ramp, duration]
                .slos(slo.requests().errorRatio().lt(1.0));   // percent
    }
}
