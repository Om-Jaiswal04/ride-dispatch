package com.ridedispatch.quote;

import com.ridedispatch.common.domain.FareCard;
import com.ridedispatch.common.domain.GeoPoint;
import com.ridedispatch.common.domain.Money;
import com.ridedispatch.common.domain.VehicleType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Currency;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

/**
 * Encodes a {@link Quote} as {@code q1.<keyId>.<payload>.<mac>}: base64url JSON payload and an HMAC-SHA256 over
 * {@code q1.<keyId>.<payload>}. Deliberately small and explicit instead of a JWT — one algorithm, no header to
 * negotiate, no way to confuse it with an access token.
 *
 * <p>Verification checks the MAC <em>before</em> parsing the payload, compares in constant time, and compares the
 * canonical encoding of the MAC (base64 has spare bits in its last character, so comparing decoded bytes would let
 * two different strings verify).
 */
public final class QuoteCodec {

    public static final String VERSION = "q1";
    public static final int MAX_TOKEN_LENGTH = 2_048;
    private static final String HMAC = "HmacSHA256";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DECODER = Base64.getUrlDecoder();

    /** The wire payload: short keys, amounts as decimal strings, instants as ISO-8601. */
    record Payload(int v, String qid, String rid, String city, String vt, double[] p, double[] d, String cell, String cur,
            String base, String km, String min, String rf, String surge, String fare, String iat, String exp) {
    }

    private final QuoteKeys keys;
    private final JsonMapper json = JsonMapper.builder().build();

    public QuoteCodec(QuoteKeys keys) {
        this.keys = keys;
    }

    public String sign(Quote q) {
        FareCard card = q.fareCard();
        Payload payload = new Payload(1, q.quoteId().toString(), q.riderId().toString(), q.cityId(), q.vehicleType().name(),
                new double[] {q.pickup().lat(), q.pickup().lng()}, new double[] {q.dropoff().lat(), q.dropoff().lng()},
                q.pickupCell(), card.currency().getCurrencyCode(), card.base().amount().toPlainString(),
                card.perKm().amount().toPlainString(), card.minimum().amount().toPlainString(), card.roadFactor().toPlainString(),
                q.surgeMultiplier().toPlainString(), q.estimatedFare().amount().toPlainString(), q.issuedAt().toString(),
                q.expiresAt().toString());
        String signingInput = VERSION + "." + keys.activeKeyId() + "." + B64.encodeToString(json.writeValueAsBytes(payload));
        String token = signingInput + "." + mac(keys.activeKey(), signingInput);
        if (token.length() > MAX_TOKEN_LENGTH) {
            throw new IllegalStateException("quote token exceeds " + MAX_TOKEN_LENGTH + " characters");
        }
        return token;
    }

    /** @throws InvalidQuoteException unless the token was issued with a configured key and is unaltered */
    public Quote verify(String token) {
        if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
            throw new InvalidQuoteException(InvalidQuoteException.Reason.MALFORMED);
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 4 || !VERSION.equals(parts[0])) {
            throw new InvalidQuoteException(InvalidQuoteException.Reason.MALFORMED);
        }
        byte[] key = keys.key(parts[1]).orElseThrow(() -> new InvalidQuoteException(InvalidQuoteException.Reason.UNKNOWN_KEY));
        String expected = mac(key, parts[0] + "." + parts[1] + "." + parts[2]);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), parts[3].getBytes(StandardCharsets.US_ASCII))) {
            throw new InvalidQuoteException(InvalidQuoteException.Reason.BAD_SIGNATURE);
        }
        try {
            return toQuote(json.readValue(B64_DECODER.decode(parts[2]), Payload.class));
        } catch (RuntimeException e) {
            // Signed by us but unreadable: a codec/version bug, never attacker input. Still refuse it.
            throw new InvalidQuoteException(InvalidQuoteException.Reason.MALFORMED);
        }
    }

    private static Quote toQuote(Payload p) {
        if (p.v() != 1 || p.p() == null || p.p().length != 2 || p.d() == null || p.d().length != 2) {
            throw new IllegalArgumentException("unsupported payload");
        }
        Currency currency = Currency.getInstance(p.cur());
        FareCard card = new FareCard(Money.of(new BigDecimal(p.base()), currency), Money.of(new BigDecimal(p.km()), currency),
                Money.of(new BigDecimal(p.min()), currency), new BigDecimal(p.rf()));
        return new Quote(UUID.fromString(p.qid()), UUID.fromString(p.rid()), p.city(), VehicleType.valueOf(p.vt()),
                GeoPoint.of(p.p()[0], p.p()[1]), GeoPoint.of(p.d()[0], p.d()[1]), p.cell(), card, new BigDecimal(p.surge()),
                Money.of(new BigDecimal(p.fare()), currency), Instant.parse(p.iat()), Instant.parse(p.exp()));
    }

    private static String mac(byte[] key, String signingInput) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key, HMAC));
            return B64.encodeToString(mac.doFinal(signingInput.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
