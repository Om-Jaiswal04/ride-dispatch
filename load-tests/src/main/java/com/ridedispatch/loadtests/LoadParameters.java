package com.ridedispatch.loadtests;

import java.time.Duration;

/** Simulation parameters, passed by the gatlingRun task as {@code rd.<name>} system properties. */
final class LoadParameters {

    private LoadParameters() {
    }

    static int integer(String name, int defaultValue) {
        return Integer.parseInt(System.getProperty("rd." + name, Integer.toString(defaultValue)));
    }

    static Duration seconds(String name, int defaultSeconds) {
        return Duration.ofSeconds(integer(name, defaultSeconds));
    }

    static Duration millis(String name, int defaultMillis) {
        return Duration.ofMillis(integer(name, defaultMillis));
    }

    static String text(String name, String defaultValue) {
        return System.getProperty("rd." + name, defaultValue);
    }

    static String baseUrl() {
        return text("baseUrl", "http://localhost:8080");
    }

    static String wsUrl() {
        return text("wsUrl", "ws://localhost:8083");
    }

    /** Shared by every load account; local development only. */
    static final String PASSWORD = "load-test-password-123";
}
