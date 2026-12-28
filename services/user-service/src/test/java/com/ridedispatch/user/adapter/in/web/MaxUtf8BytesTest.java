package com.ridedispatch.user.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/** Exercises the constraint through a real Bean Validation provider, including its annotation wiring. */
class MaxUtf8BytesTest {

    record Probe(@MaxUtf8Bytes(72) String password) {
    }

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();

    @AfterAll
    static void close() {
        FACTORY.close();
    }

    private static boolean valid(String value) {
        return VALIDATOR.validate(new Probe(value)).isEmpty();
    }

    @Test
    void countsBytesNotCharacters() {
        assertThat(valid("a".repeat(72))).isTrue();
        assertThat(valid("a".repeat(73))).isFalse();
        assertThat(valid("é".repeat(36))).as("36 chars = 72 bytes").isTrue();
        assertThat(valid("é".repeat(37))).as("37 chars = 74 bytes").isFalse();
        assertThat(valid("😀".repeat(19))).as("19 emoji = 76 bytes").isFalse();
    }

    @Test
    void nullIsLeftToNotNull() {
        assertThat(valid(null)).isTrue();
    }

    @Test
    void messageMentionsTheLimit() {
        assertThat(VALIDATOR.validate(new Probe("a".repeat(80))))
                .singleElement().satisfies(v -> assertThat(v.getMessage()).contains("72"));
    }
}
