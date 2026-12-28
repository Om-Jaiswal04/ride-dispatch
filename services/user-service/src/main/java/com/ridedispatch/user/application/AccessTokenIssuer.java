package com.ridedispatch.user.application;

import com.ridedispatch.common.domain.Role;
import com.ridedispatch.user.domain.User;
import java.util.Set;
import java.util.UUID;
import java.time.Duration;

/** Port for minting signed access tokens. */
public interface AccessTokenIssuer {

    record AccessToken(String value, Duration expiresIn) {
    }

    AccessToken issue(User user);

    /** Token for a service client (client credentials): subject = stable client UUID, plus a client_id claim. */
    AccessToken issueForClient(UUID subject, String clientId, Set<Role> roles);
}
