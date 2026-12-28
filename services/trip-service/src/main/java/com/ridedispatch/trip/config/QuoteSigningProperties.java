package com.ridedispatch.trip.config;

import com.ridedispatch.quote.QuoteKeys;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rd.quotes.*}: the keys pricing-service signs quotes with (base64, ≥ 32 bytes). trip-service only verifies,
 * so during a rotation it simply lists both keys. Required — there is deliberately no default.
 */
@ConfigurationProperties("rd.quotes")
record QuoteSigningProperties(String activeKeyId, Map<String, String> keys) {

    QuoteKeys quoteKeys() {
        if (activeKeyId == null || keys == null || keys.isEmpty()) {
            throw new IllegalStateException("rd.quotes.active-key-id and rd.quotes.keys must be configured");
        }
        return QuoteKeys.fromBase64(activeKeyId, keys);
    }

    @Override
    public String toString() {
        return "QuoteSigningProperties[activeKeyId=" + activeKeyId + "]";
    }
}
