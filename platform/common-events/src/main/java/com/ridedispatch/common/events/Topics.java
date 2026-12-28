package com.ridedispatch.common.events;

/**
 * Kafka topic names. The {@code .vN} suffix is the contract version: a breaking schema change creates a new topic
 * that runs side by side with the old one until all consumers migrate.
 */
public final class Topics {

    /** Raw driver location pings. Key: driverId. */
    public static final String DRIVER_LOCATION = "driver.location.v1";
    /** Trip lifecycle facts, published via the trip-service outbox. Key: tripId. */
    public static final String TRIP_EVENTS = "trip.events.v1";
    /** Offer lifecycle facts from dispatch. Key: tripId. */
    public static final String DISPATCH_EVENTS = "dispatch.events.v1";
    /** Payment saga facts. Key: tripId. */
    public static final String PAYMENT_EVENTS = "payment.events.v1";
    /** Messages to push to a connected user via the realtime gateway. Key: userId. */
    public static final String NOTIFICATIONS = "notifications.v1";
    /** Surge multipliers per H3 cell (compacted). Key: h3 cell. */
    public static final String SURGE = "surge.v1";
    /** Available drivers per H3 cell, sampled by pricing-service for the surge topology. Key: city id. */
    public static final String SURGE_SUPPLY = "surge.supply.v1";

    static final String DEAD_LETTER_SUFFIX = ".DLT";

    private Topics() {
    }

    /** Dead-letter topic for poison messages from {@code topic}. */
    public static String deadLetterOf(String topic) {
        if (topic.isBlank() || topic.endsWith(DEAD_LETTER_SUFFIX)) {
            throw new IllegalArgumentException("not a source topic: '" + topic + "'");
        }
        return topic + DEAD_LETTER_SUFFIX;
    }
}
