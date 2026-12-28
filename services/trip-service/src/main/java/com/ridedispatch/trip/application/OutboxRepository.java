package com.ridedispatch.trip.application;

import com.ridedispatch.common.events.EventEnvelope;

/** Port: append events to the transactional outbox. Must run inside the transaction that changed the aggregate. */
public interface OutboxRepository {

    void append(EventEnvelope<?> event);
}
