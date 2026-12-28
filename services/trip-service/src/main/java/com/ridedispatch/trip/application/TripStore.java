package com.ridedispatch.trip.application;

import com.ridedispatch.trip.domain.Trip;
import org.springframework.stereotype.Component;

/**
 * Saves a trip together with its integration events, in the caller's transaction (transactional outbox, ADR-0005):
 * either both the state change and its events are committed, or neither. Every use case writes trips through here.
 */
@Component
public class TripStore {

    private final TripRepository trips;
    private final OutboxRepository outbox;

    public TripStore(TripRepository trips, OutboxRepository outbox) {
        this.trips = trips;
        this.outbox = outbox;
    }

    public void insert(Trip trip) {
        trips.insert(trip);
        TripEventFactory.eventsFor(trip).forEach(outbox::append);
    }

    public void update(Trip trip) {
        trips.update(trip);
        TripEventFactory.eventsFor(trip).forEach(outbox::append);
    }
}
