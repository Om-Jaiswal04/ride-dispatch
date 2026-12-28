package com.ridedispatch.user.application;

import com.ridedispatch.user.domain.Email;
import com.ridedispatch.user.domain.User;
import java.util.Optional;
import java.util.UUID;

/** Persistence port for accounts. */
public interface UserRepository {

    /** @throws DuplicateUserException if the email or phone number is already registered */
    void insert(User user);

    Optional<User> findById(UUID id);

    Optional<User> findByEmail(Email email);
}
