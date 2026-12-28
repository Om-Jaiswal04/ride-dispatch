package com.ridedispatch.quote;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * HMAC keys by id. New quotes are signed with the active key; every listed key verifies, so a key can be rotated
 * without rejecting quotes issued just before the switch: add the new key, make it active, remove the old one after
 * the quote lifetime.
 */
public final class QuoteKeys {

    public static final int MIN_KEY_BYTES = 32;

    private final String activeKeyId;
    private final Map<String, byte[]> keys;

    public QuoteKeys(String activeKeyId, Map<String, byte[]> keys) {
        Objects.requireNonNull(activeKeyId, "activeKeyId");
        Map<String, byte[]> copy = new HashMap<>();
        keys.forEach((id, key) -> {
            if (!id.matches("[A-Za-z0-9_-]{1,32}")) {
                throw new IllegalArgumentException("quote key id must be 1-32 letters, digits, '_' or '-'");
            }
            if (key.length < MIN_KEY_BYTES) {
                throw new IllegalArgumentException("quote key " + id + " must have at least " + MIN_KEY_BYTES + " bytes");
            }
            copy.put(id, key.clone());
        });
        if (!copy.containsKey(activeKeyId)) {
            throw new IllegalArgumentException("active quote key " + activeKeyId + " is not configured");
        }
        this.activeKeyId = activeKeyId;
        this.keys = Map.copyOf(copy);
    }

    /** Keys given as base64 (how they appear in configuration). */
    public static QuoteKeys fromBase64(String activeKeyId, Map<String, String> base64Keys) {
        Map<String, byte[]> decoded = new HashMap<>();
        base64Keys.forEach((id, value) -> decoded.put(id, java.util.Base64.getDecoder().decode(value.trim())));
        return new QuoteKeys(activeKeyId, decoded);
    }

    String activeKeyId() {
        return activeKeyId;
    }

    byte[] activeKey() {
        return keys.get(activeKeyId);
    }

    Optional<byte[]> key(String id) {
        return Optional.ofNullable(keys.get(id));
    }

    @Override
    public String toString() {
        return "QuoteKeys[active=" + activeKeyId + ", ids=" + keys.keySet() + "]";   // never the key material
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof QuoteKeys other && activeKeyId.equals(other.activeKeyId) && keys.keySet().equals(other.keys.keySet())
                && keys.entrySet().stream().allMatch(e -> Arrays.equals(e.getValue(), other.keys.get(e.getKey())));
    }

    @Override
    public int hashCode() {
        return activeKeyId.hashCode();
    }
}
