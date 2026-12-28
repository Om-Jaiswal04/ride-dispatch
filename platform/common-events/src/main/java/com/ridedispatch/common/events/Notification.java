package com.ridedispatch.common.events;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A message to push to one connected user, on {@link Topics#NOTIFICATIONS} (key: user id). realtime-gateway forwards
 * {@code message} verbatim to the user's socket(s). Delivery is best effort: anything a client must not miss also has a
 * pull endpoint.
 *
 * @param message JSON object sent to the client; must contain a {@code type}
 */
public record Notification(UUID userId, Map<String, Object> message) {

    public Notification {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(message, "message");
        if (!(message.get("type") instanceof String)) {
            throw new IllegalArgumentException("notification message needs a string 'type'");
        }
        message = Map.copyOf(message);
    }
}
