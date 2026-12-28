package com.ridedispatch.user.adapter.out.security;

import com.ridedispatch.user.application.PasswordHasher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Delegates to Spring's {@code DelegatingPasswordEncoder} (bcrypt today). Hashes are stored with an algorithm prefix
 * ({@code {bcrypt}...}), so the algorithm can be upgraded later without invalidating existing passwords.
 */
@Component
class SpringPasswordHasher implements PasswordHasher {

    private final PasswordEncoder encoder;

    SpringPasswordHasher(PasswordEncoder encoder) {
        this.encoder = encoder;
    }

    @Override
    public String hash(String rawPassword) {
        String hash = encoder.encode(rawPassword);
        if (hash == null) {
            throw new IllegalStateException("password encoder returned null");
        }
        return hash;
    }

    @Override
    public boolean matches(String rawPassword, String hash) {
        return encoder.matches(rawPassword, hash);
    }
}
