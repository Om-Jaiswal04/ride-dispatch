package com.ridedispatch.user.application;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** OAuth2 client-credentials grant (RFC 6749 §4.4) for service-to-service calls. */
@Service
public class ServiceTokenService {

    private final Map<String, AuthProperties.ServiceClient> clients;
    private final PasswordHasher hasher;
    private final AccessTokenIssuer issuer;
    private final String timingEqualizerHash;

    public ServiceTokenService(AuthProperties properties, PasswordHasher hasher, AccessTokenIssuer issuer) {
        this.clients = properties.clients().stream()
                .collect(Collectors.toUnmodifiableMap(AuthProperties.ServiceClient::id, Function.identity()));
        this.hasher = hasher;
        this.issuer = issuer;
        this.timingEqualizerHash = hasher.hash(UUID.randomUUID().toString());
    }

    /** @return a token if the credentials are valid; empty for an unknown client or wrong secret (indistinguishable) */
    public Optional<AccessTokenIssuer.AccessToken> issue(String clientId, String clientSecret) {
        AuthProperties.ServiceClient client = clients.get(clientId);
        if (client == null) {
            hasher.matches(clientSecret, timingEqualizerHash);
            return Optional.empty();
        }
        if (!hasher.matches(clientSecret, client.secret())) {
            return Optional.empty();
        }
        return Optional.of(issuer.issueForClient(subjectOf(clientId), clientId, client.roles()));
    }

    /** Stable UUID subject per client, so service tokens pass the same "sub is a UUID" validation as user tokens. */
    static UUID subjectOf(String clientId) {
        return UUID.nameUUIDFromBytes(("service-client:" + clientId).getBytes(StandardCharsets.UTF_8));
    }
}
