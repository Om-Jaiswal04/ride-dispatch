package com.ridedispatch.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class QuoteCodecTest {

    static final byte[] KEY_1 = "quote-test-key-number-one-32-bytes!!".getBytes(StandardCharsets.UTF_8);
    static final byte[] KEY_2 = "quote-test-key-number-two-32-bytes!!".getBytes(StandardCharsets.UTF_8);
    static final QuoteCodec CODEC = new QuoteCodec(new QuoteKeys("k1", Map.of("k1", KEY_1)));
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.";

    static Quote quote() {
        FareCard card = new FareCard(Money.of("40", "INR"), Money.of("12", "INR"), Money.of("60", "INR"), new BigDecimal("1.35"));
        Instant now = Instant.parse("2026-12-28T10:00:00.123456Z");
        return new Quote(UUID.randomUUID(), UUID.randomUUID(), "blr", VehicleType.PREMIUM, GeoPoint.of(12.975649, 77.606651),
                GeoPoint.of(12.9352, 77.6245), "8861892593fffff", card, new BigDecimal("1.40"), Money.of("259.18", "INR"), now,
                now.plusSeconds(120));
    }

    @Test
    void roundTripsEveryFieldExactly() {
        Quote q = quote();
        String token = CODEC.sign(q);
        assertThat(token).startsWith("q1.k1.").hasSizeLessThan(QuoteCodec.MAX_TOKEN_LENGTH);
        assertThat(CODEC.verify(token)).isEqualTo(q);
    }

    @Property(tries = 300)
    void changingAnySingleCharacterIsDetected(@ForAll @IntRange(min = 0, max = 10_000) int position,
            @ForAll @IntRange(min = 0, max = 64) int replacement) {
        String token = CODEC.sign(quote());
        int at = position % token.length();
        char swapped = ALPHABET.charAt(replacement % ALPHABET.length());
        if (swapped == token.charAt(at)) {
            return;
        }
        String tampered = token.substring(0, at) + swapped + token.substring(at + 1);
        assertThatThrownBy(() -> CODEC.verify(tampered)).isInstanceOf(InvalidQuoteException.class);
    }

    @Test
    void aReSignedPayloadWithChangedFareNeedsTheKey() {
        String token = CODEC.sign(quote());
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[2]), StandardCharsets.UTF_8)
                .replace("\"fare\":\"259.18\"", "\"fare\":\"1.00\"");
        String forged = parts[0] + "." + parts[1] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + parts[3];
        assertThatThrownBy(() -> CODEC.verify(forged)).isInstanceOf(InvalidQuoteException.class)
                .extracting(e -> ((InvalidQuoteException) e).reason()).isEqualTo(InvalidQuoteException.Reason.BAD_SIGNATURE);

        QuoteCodec attacker = new QuoteCodec(new QuoteKeys("k1", Map.of("k1", KEY_2)));
        assertThatThrownBy(() -> CODEC.verify(attacker.sign(quote()))).as("same key id, wrong key")
                .extracting(e -> ((InvalidQuoteException) e).reason()).isEqualTo(InvalidQuoteException.Reason.BAD_SIGNATURE);
    }

    @Test
    void keysRotateWithoutBreakingRecentQuotes() {
        String oldToken = CODEC.sign(quote());
        QuoteCodec rotated = new QuoteCodec(new QuoteKeys("k2", Map.of("k1", KEY_1, "k2", KEY_2)));
        assertThat(rotated.verify(oldToken)).isNotNull();
        String newToken = rotated.sign(quote());
        assertThat(newToken).startsWith("q1.k2.");
        assertThatThrownBy(() -> CODEC.verify(newToken)).extracting(e -> ((InvalidQuoteException) e).reason())
                .isEqualTo(InvalidQuoteException.Reason.UNKNOWN_KEY);
    }

    @Test
    void malformedTokensAreRejectedWithoutParsing() {
        String token = CODEC.sign(quote());
        for (String bad : new String[] {"", "q1", "q1.k1.x", token + ".extra", "q2" + token.substring(2), "x".repeat(3_000),
                token.replace("q1.k1.", "q1..")}) {
            assertThatThrownBy(() -> CODEC.verify(bad)).as(bad.length() > 40 ? bad.substring(0, 40) : bad)
                    .isInstanceOf(InvalidQuoteException.class);
        }
        assertThatThrownBy(() -> CODEC.verify(null)).isInstanceOf(InvalidQuoteException.class);
    }

    @Test
    void keysMustBeLongEnoughAndTheActiveOneConfigured() {
        assertThatIllegalArgumentException().isThrownBy(() -> new QuoteKeys("k1", Map.of("k1", new byte[16])));
        assertThatIllegalArgumentException().isThrownBy(() -> new QuoteKeys("k9", Map.of("k1", KEY_1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new QuoteKeys("bad id", Map.of("bad id", KEY_1)));
        assertThat(new QuoteKeys("k1", Map.of("k1", KEY_1)).toString()).doesNotContain("quote-test-key");
        QuoteKeys fromConfig = QuoteKeys.fromBase64("k1", Map.of("k1", Base64.getEncoder().encodeToString(KEY_1)));
        assertThat(fromConfig).isEqualTo(new QuoteKeys("k1", Map.of("k1", KEY_1)));
    }

    @Test
    void quotesValidateTheirOwnShape() {
        Quote q = quote();
        assertThat(q.isExpiredAt(q.expiresAt())).isTrue();
        assertThat(q.isExpiredAt(q.expiresAt().minusNanos(1000))).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> new Quote(q.quoteId(), q.riderId(), q.cityId(), q.vehicleType(),
                q.pickup(), q.dropoff(), "not-a-cell", q.fareCard(), q.surgeMultiplier(), q.estimatedFare(), q.issuedAt(), q.expiresAt()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Quote(q.quoteId(), q.riderId(), q.cityId(), q.vehicleType(),
                q.pickup(), q.dropoff(), q.pickupCell(), q.fareCard(), new BigDecimal("0.90"), q.estimatedFare(), q.issuedAt(), q.expiresAt()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Quote(q.quoteId(), q.riderId(), q.cityId(), q.vehicleType(),
                q.pickup(), q.dropoff(), q.pickupCell(), q.fareCard(), q.surgeMultiplier(), q.estimatedFare(), q.issuedAt(), q.issuedAt()));
        assertThatIllegalArgumentException().isThrownBy(() -> new Quote(q.quoteId(), q.riderId(), q.cityId(), q.vehicleType(),
                q.pickup(), q.dropoff(), q.pickupCell(), q.fareCard(), new BigDecimal("1.255"), q.estimatedFare(), q.issuedAt(), q.expiresAt()));
    }
}
