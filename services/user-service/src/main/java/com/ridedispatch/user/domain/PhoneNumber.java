package com.ridedispatch.user.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/** A phone number in E.164 format, e.g. {@code +919812345678}. */
public record PhoneNumber(String value) {

    public static final String E164 = "^\\+[1-9][0-9]{7,14}$";
    private static final Pattern PATTERN = Pattern.compile(E164);

    public PhoneNumber {
        Objects.requireNonNull(value, "value");
        value = value.strip();
        if (!PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("phone number must be in E.164 format, e.g. +919812345678");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
