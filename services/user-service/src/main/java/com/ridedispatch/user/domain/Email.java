package com.ridedispatch.user.domain;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An email address, normalized to lower case so uniqueness is case-insensitive ({@code A@x.com} and
 * {@code a@x.com} are one account). Syntax checking is deliberately loose: real validation is a confirmation mail.
 */
public record Email(String value) {

    public static final int MAX_LENGTH = 254;
    private static final Pattern SHAPE = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public Email {
        Objects.requireNonNull(value, "value");
        value = value.strip().toLowerCase(Locale.ROOT);
        if (value.length() > MAX_LENGTH || !SHAPE.matcher(value).matches()) {
            throw new IllegalArgumentException("not a valid email address");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
