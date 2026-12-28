package com.ridedispatch.user.domain;

import com.ridedispatch.common.domain.Role;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A platform account. One role per account: a person who both rides and drives has two accounts. */
public record User(UUID id, Role role, String name, Email email, PhoneNumber phone, String passwordHash, Instant createdAt) {

    public static final int MAX_NAME_LENGTH = 100;

    public User {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(email, "email");
        Objects.requireNonNull(phone, "phone");
        Objects.requireNonNull(passwordHash, "passwordHash");
        Objects.requireNonNull(createdAt, "createdAt");
        name = name.strip();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("name must be 1-" + MAX_NAME_LENGTH + " characters");
        }
    }

    /** Never print the password hash (records include every component in toString by default). */
    @Override
    public String toString() {
        return "User[id=" + id + ", role=" + role + ", email=" + email + "]";
    }
}
