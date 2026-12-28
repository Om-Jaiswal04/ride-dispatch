package com.ridedispatch.trip.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.trip.application.TripErrorCode;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CursorsTest {

    @Test
    void roundTripsAndIsUrlSafe() {
        UUID id = UUID.randomUUID();
        String cursor = Cursors.encode(id);
        assertThat(cursor).matches("[A-Za-z0-9_-]+");
        assertThat(Cursors.decode(cursor)).isEqualTo(id);
    }

    @Test
    void absentCursorMeansFirstPage() {
        assertThat(Cursors.decode(null)).isNull();
        assertThat(Cursors.decode("")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"!!!", "abc", "djE6bm90LWEtdXVpZA"})   // last: base64url("v1:not-a-uuid")
    void rejectsGarbageWithA400(String cursor) {
        assertThatThrownBy(() -> Cursors.decode(cursor)).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(TripErrorCode.INVALID_CURSOR);
    }

    @Test
    void rejectsRawUuidsBecauseCursorsAreVersioned() {
        String unversioned = Base64.getUrlEncoder().withoutPadding().encodeToString(UUID.randomUUID().toString().getBytes());
        assertThatThrownBy(() -> Cursors.decode(unversioned)).isInstanceOf(ApiException.class);
    }
}
