package com.ridedispatch.user.application;

import com.ridedispatch.user.domain.User;
import java.time.Duration;

/** Port for minting signed access tokens. */
public interface AccessTokenIssuer {

    record AccessToken(String value, Duration expiresIn) {
    }

    AccessToken issue(User user);
}
