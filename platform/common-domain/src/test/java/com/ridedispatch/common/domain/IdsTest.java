package com.ridedispatch.common.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class IdsTest {

    private static final Instant T0 = Instant.parse("2026-12-28T10:15:30.123Z");

    private static Clock fixed(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    @Test
    void producesVersion7WithRfcVariant() {
        UUID id = Ids.newId();
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void embedsTheClockTimestamp() {
        UUID id = Ids.newId(fixed(T0));
        assertThat(Ids.epochMillis(id)).isEqualTo(T0.toEpochMilli());
    }

    @Test
    void timestampOccupiesTheFirst48BitsOfTheCanonicalString() {
        UUID id = Ids.newId(fixed(T0));
        String hexMillis = String.format("%012x", T0.toEpochMilli());
        assertThat(id.toString().replace("-", "")).startsWith(hexMillis);
    }

    @Test
    void idsAreOrderedAcrossMilliseconds() {
        UUID earlier = Ids.newId(fixed(T0));
        UUID later = Ids.newId(fixed(T0.plusMillis(1)));
        assertThat(earlier).isLessThan(later);
        assertThat(earlier.toString()).isLessThan(later.toString());
    }

    @Test
    void bitLayoutIsExact() {
        UUID id = Ids.uuidV7(0x0123_4567_89ABL, -1L, -1L);
        assertThat(id).hasToString("01234567-89ab-7fff-bfff-ffffffffffff");
        UUID zeros = Ids.uuidV7(0L, 0L, 0L);
        assertThat(zeros).hasToString("00000000-0000-7000-8000-000000000000");
    }

    @Test
    void rejectsTimestampsOutside48Bits() {
        assertThatIllegalArgumentException().isThrownBy(() -> Ids.uuidV7(-1L, 0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> Ids.uuidV7(1L << 48, 0, 0));
    }

    @Test
    void epochMillisRejectsNonV7() {
        assertThatIllegalArgumentException().isThrownBy(() -> Ids.epochMillis(UUID.randomUUID()));
    }

    @Test
    void isUniqueUnderConcurrencyWithinTheSameMillisecond() {
        Clock clock = fixed(T0);
        Set<UUID> ids = ConcurrentHashMap.newKeySet();
        IntStream.range(0, 200_000).parallel().forEach(i -> ids.add(Ids.newId(clock)));
        assertThat(ids).hasSize(200_000);
    }

    @Test
    void sequentialGenerationIsUnique() {
        Set<UUID> ids = new HashSet<>();
        for (int i = 0; i < 100_000; i++) {
            assertThat(ids.add(Ids.newId())).isTrue();
        }
    }
}
