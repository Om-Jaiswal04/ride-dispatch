package com.ridedispatch.trip.adapter.in.web;

import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.trip.application.TripErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Opaque pagination cursors. Clients must treat them as tokens; the versioned encoding lets the server change what a
 * cursor contains later without breaking clients holding old ones.
 */
final class Cursors {

    private static final String PREFIX = "v1:";

    private Cursors() {
    }

    static String encode(UUID lastId) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((PREFIX + lastId).getBytes(StandardCharsets.UTF_8));
    }

    static @Nullable UUID decode(@Nullable String cursor) {
        if (cursor == null || cursor.isEmpty()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (raw.startsWith(PREFIX)) {
                return UUID.fromString(raw.substring(PREFIX.length()));
            }
        } catch (IllegalArgumentException e) {
            // fall through
        }
        throw new ApiException(TripErrorCode.INVALID_CURSOR, "The cursor is invalid. Use a nextCursor value returned by this API.");
    }
}
