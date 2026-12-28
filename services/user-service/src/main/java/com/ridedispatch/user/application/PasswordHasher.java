package com.ridedispatch.user.application;

/** Port for one-way password hashing (implemented with a slow, salted algorithm). */
public interface PasswordHasher {

    String hash(String rawPassword);

    boolean matches(String rawPassword, String hash);
}
