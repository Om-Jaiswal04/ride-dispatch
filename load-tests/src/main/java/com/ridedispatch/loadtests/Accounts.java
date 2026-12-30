package com.ridedispatch.loadtests;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.doIf;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jmesPath;
import static io.gatling.javaapi.core.CoreDsl.pause;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import java.time.Duration;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Load-test accounts, derived from an index so every run reuses them ({@link AccountsSimulation} creates them once).
 * Driver phones are +918…, rider phones +9191…, so they never collide with each other, the simulator's (+916/+917)
 * or the local operator account (+919000000001).
 */
final class Accounts {

    private Accounts() {
    }

    static Iterator<Map<String, Object>> drivers(int firstIndex) {
        AtomicInteger next = new AtomicInteger(firstIndex);
        return Stream.generate(() -> {
            int index = next.getAndIncrement();
            return Map.<String, Object>of("index", index, "email", "load-driver-" + index + "@load.ride-dispatch.test",
                    "phone", "+918" + String.format(Locale.ROOT, "%09d", index),
                    "plate", "LD" + String.format(Locale.ROOT, "%07d", index),
                    "lat", Area.lat(), "lng", Area.lng());
        }).iterator();
    }

    static Iterator<Map<String, Object>> riders(int firstIndex) {
        AtomicInteger next = new AtomicInteger(firstIndex);
        return Stream.generate(() -> {
            int index = next.getAndIncrement();
            return Map.<String, Object>of("index", index, "email", "load-rider-" + index + "@load.ride-dispatch.test",
                    "phone", "+9191" + String.format(Locale.ROOT, "%08d", index));   // not +91900…: the local operator has one
        }).iterator();
    }

    static ChainBuilder signupDriver() {
        return withRetries(http("signup").post("/api/v1/auth/signup")
                .body(StringBody("""
                        {"role":"DRIVER","name":"Load Driver #{index}","email":"#{email}","phone":"#{phone}",\
                        "password":"%s","vehicle":{"type":"ECONOMY","plate":"#{plate}"}}""".formatted(LoadParameters.PASSWORD)))
                .check(status().in(201, 409)));
    }

    static ChainBuilder signupRider() {
        return withRetries(http("signup").post("/api/v1/auth/signup")
                .body(StringBody("""
                        {"role":"RIDER","name":"Load Rider #{index}","email":"#{email}","phone":"#{phone}",\
                        "password":"%s"}""".formatted(LoadParameters.PASSWORD)))
                .check(status().in(201, 409)));
    }

    /** Saves the access token as {@code token}. */
    static ChainBuilder login() {
        return withRetries(http("login").post("/api/v1/auth/login")
                .body(StringBody("{\"email\":\"#{email}\",\"password\":\"" + LoadParameters.PASSWORD + "\"}"))
                .check(status().is(200), jmesPath("access_token").saveAs("token")));
    }

    /**
     * Like a real client: an overloaded user-service sheds requests with 503 (bcrypt is deliberately expensive), so
     * up to 5 attempts, each retry after 1-3 s. A user that still fails stops here.
     */
    private static ChainBuilder withRetries(io.gatling.javaapi.http.HttpRequestActionBuilder request) {
        return exec(session -> session)
                .tryMax(5, "attempt").on(
                        doIf(session -> session.getInt("attempt") > 0).then(pause(Duration.ofSeconds(1), Duration.ofSeconds(3)))
                                .exec(request))
                .exitHereIfFailed();
    }
}
