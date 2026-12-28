package com.ridedispatch.user.application;

/** Raised by {@link UserRepository#insert} when a unique attribute is already taken. */
public class DuplicateUserException extends RuntimeException {

    public enum Field { EMAIL, PHONE, PLATE }

    private final Field field;

    public DuplicateUserException(Field field, Throwable cause) {
        super(field + " already registered", cause);
        this.field = field;
    }

    public Field field() {
        return field;
    }
}
