package com.ridedispatch.pricing.application;

import com.ridedispatch.quote.QuoteKeys;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rd.quotes.*}: the HMAC keys quotes are signed with (base64, ≥ 32 bytes). trip-service holds the same keys to
 * verify. Required — there is deliberately no default key.
 */
@ConfigurationProperties("rd.quotes")
public record QuoteSigningProperties(String activeKeyId, Map<String, String> keys) {

    public QuoteKeys quoteKeys() {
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
