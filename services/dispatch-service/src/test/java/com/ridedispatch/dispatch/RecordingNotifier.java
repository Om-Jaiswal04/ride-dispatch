package com.ridedispatch.dispatch;

import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.VehicleType;
import com.ridedispatch.dispatch.application.Notifier;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Captures notifications; optionally reacts to offers (simulated drivers). */
final class RecordingNotifier implements Notifier {

    record OfferSent(UUID driverId, UUID offerId, UUID tripId, double distanceMeters, Instant expiresAt) {
    }

    record Closed(UUID driverId, UUID offerId, String reason) {
    }

    final List<OfferSent> offers = new CopyOnWriteArrayList<>();
    final List<Closed> closed = new CopyOnWriteArrayList<>();
    volatile Consumer<OfferSent> onOffer = offer -> { };

    void reset() {
        offers.clear();
        closed.clear();
        onOffer = offer -> { };
    }

    List<OfferSent> offersFor(UUID tripId) {
        return offers.stream().filter(o -> o.tripId().equals(tripId)).toList();
    }

    @Override
    public void offer(UUID driverId, UUID offerId, UUID tripId, GeoPoint pickup, VehicleType vehicleType, double distanceMeters,
            Instant expiresAt) {
        OfferSent sent = new OfferSent(driverId, offerId, tripId, distanceMeters, expiresAt);
        offers.add(sent);
        onOffer.accept(sent);
    }

    @Override
    public void offerClosed(UUID driverId, UUID offerId, String reason) {
        closed.add(new Closed(driverId, offerId, reason));
    }
}
