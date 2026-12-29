package com.ridedispatch.trip.application;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.events.EventEnvelope;
import com.ridedispatch.common.events.TripEvents;
import com.ridedispatch.trip.domain.Trip;
import com.ridedispatch.trip.domain.TripStatus;
import com.ridedispatch.trip.domain.TripTransition;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Turns a trip's recorded transitions into the integration events other services consume. */
final class TripEventFactory {

    static final String PRODUCER = "trip-service";

    private TripEventFactory() {
    }

    static List<EventEnvelope<?>> eventsFor(Trip trip) {
        Trip.Snapshot s = trip.snapshot();
        List<EventEnvelope<?>> events = new ArrayList<>();
        for (TripTransition t : trip.pendingTransitions()) {
            Instant at = t.occurredAt();
            Object payload = switch (t.to()) {
                case SEARCHING -> t.from() == null
                        ? new TripEvents.TripRequested(s.id(), s.riderId(), s.cityId(), s.vehicleType(), location(s.pickup()),
                                location(s.dropoff()), s.estimatedFare().amount().toPlainString(),
                                s.estimatedFare().currency().getCurrencyCode(), at, s.pickupCell())
                        : new TripEvents.TripReturnedToSearching(s.id(), s.riderId(), Objects.requireNonNull(t.actorId()),
                                s.cityId(), s.vehicleType(), location(s.pickup()), at);
                case DRIVER_ASSIGNED -> new TripEvents.TripDriverAssigned(s.id(), s.riderId(), driver(s), s.cityId(), at);
                case DRIVER_ARRIVED -> new TripEvents.TripDriverArrived(s.id(), s.riderId(), driver(s), s.cityId(), at);
                case IN_PROGRESS -> new TripEvents.TripStarted(s.id(), s.riderId(), driver(s), s.cityId(), at);
                case COMPLETED -> new TripEvents.TripCompleted(s.id(), s.riderId(), driver(s), s.cityId(),
                        Objects.requireNonNull(s.finalFare()).amount().toPlainString(),
                        s.finalFare().currency().getCurrencyCode(), at);
                case CANCELLED -> new TripEvents.TripCancelled(s.id(), s.riderId(), s.driverId(), s.cityId(), t.actor().name(),
                        t.reason(), Objects.requireNonNull(t.from()).name(), at,
                        s.cancellationFee() == null ? null : s.cancellationFee().amount().toPlainString(),
                        s.cancellationFee() == null ? null : s.cancellationFee().currency().getCurrencyCode());
                case NO_DRIVER_FOUND -> new TripEvents.TripNoDriverFound(s.id(), s.riderId(), s.cityId(), at);
            };
            events.add(EventEnvelope.create(eventType(t.to(), t.from()), TripEvents.SCHEMA_VERSION, s.id().toString(),
                    PRODUCER, payload, Clock.fixed(at, ZoneOffset.UTC)));
        }
        return events;
    }

    private static String eventType(TripStatus to, TripStatus from) {
        return switch (to) {
            case SEARCHING -> from == null ? TripEvents.REQUESTED : TripEvents.RETURNED_TO_SEARCHING;
            case DRIVER_ASSIGNED -> TripEvents.DRIVER_ASSIGNED;
            case DRIVER_ARRIVED -> TripEvents.DRIVER_ARRIVED;
            case IN_PROGRESS -> TripEvents.STARTED;
            case COMPLETED -> TripEvents.COMPLETED;
            case CANCELLED -> TripEvents.CANCELLED;
            case NO_DRIVER_FOUND -> TripEvents.NO_DRIVER_FOUND;
        };
    }

    private static UUID driver(Trip.Snapshot s) {
        return Objects.requireNonNull(s.driverId(), "an assigned trip has a driver");
    }

    private static TripEvents.Location location(GeoPoint p) {
        return new TripEvents.Location(p.lat(), p.lng());
    }
}
