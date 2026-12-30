package com.ridedispatch.loadtests;

import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.core.CoreDsl.slo;
import static io.gatling.javaapi.http.HttpDsl.http;

import io.gatling.javaapi.core.Simulation;
import java.time.Duration;

/**
 * Creates the load-test accounts once, at a rate user-service sustains (every signup costs a bcrypt hash, even for
 * an existing email: the duplicate is detected by the unique index after hashing). Existing accounts answer 409.
 *
 * <p>{@code ./gradlew :load-tests:gatlingRun -Psimulation=AccountsSimulation -Pdrivers=13125 -Priders=1200}
 */
public final class AccountsSimulation extends Simulation {

    private final int drivers = LoadParameters.integer("drivers", 1_000);
    private final int riders = LoadParameters.integer("riders", 600);
    private final int rate = LoadParameters.integer("rate", 40);

    {
        setUp(scenario("driver accounts").feed(Accounts.drivers(0)).exec(Accounts.signupDriver())
                        .injectOpen(constantUsersPerSec(rate).during(Duration.ofSeconds(Math.max(1, drivers / rate))))
                        .andThen(scenario("rider accounts").feed(Accounts.riders(0)).exec(Accounts.signupRider())
                                .injectOpen(constantUsersPerSec(rate).during(Duration.ofSeconds(Math.max(1, riders / rate))))))
                .protocols(http.baseUrl(LoadParameters.baseUrl()).contentTypeHeader("application/json").shareConnections())
                .slos(slo.requests().errorRatio().lt(1.0));   // percent
    }
}
