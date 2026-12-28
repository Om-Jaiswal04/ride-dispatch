package com.ridedispatch.common.events;

/**
 * Kafka record header names. Routing metadata is duplicated into headers so infrastructure (DLT handlers,
 * tracing, Kafka UI filters) can act on a record without deserializing its payload.
 */
public final class EventHeaders {

    /** W3C Trace Context header; propagates one distributed trace across Kafka hops. */
    public static final String TRACEPARENT = "traceparent";
    public static final String EVENT_ID = "rd-event-id";
    public static final String EVENT_TYPE = "rd-event-type";
    public static final String SCHEMA_VERSION = "rd-schema-version";

    private EventHeaders() {
    }
}
