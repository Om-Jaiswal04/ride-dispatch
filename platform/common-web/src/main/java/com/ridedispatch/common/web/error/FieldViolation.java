package com.ridedispatch.common.web.error;

/** One validation failure: which input was wrong and why. Serialized into the {@code errors} member. */
public record FieldViolation(String field, String message) {
}
