package com.ridedispatch.common.security;

import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtValidators;

/** The validation rules every resource server applies on top of the signature check. */
public final class RdJwtValidators {

    private RdJwtValidators() {
    }

    /** {@code exp}/{@code nbf} (with Spring's default 60 s clock skew), {@code iss}, {@code aud}, and a UUID {@code sub}. */
    public static OAuth2TokenValidator<Jwt> create(String issuer, String audience) {
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                audience(audience),
                RdJwtValidators::subjectIsUuid);
    }

    private static OAuth2TokenValidator<Jwt> audience(String audience) {
        return jwt -> {
            List<String> aud = jwt.getAudience();
            return aud != null && aud.contains(audience)
                    ? OAuth2TokenValidatorResult.success()
                    : failure("The required audience is missing");
        };
    }

    private static OAuth2TokenValidatorResult subjectIsUuid(Jwt jwt) {
        String subject = jwt.getClaimAsString(JwtClaimNames.SUB);
        if (subject != null) {
            try {
                UUID.fromString(subject);
                return OAuth2TokenValidatorResult.success();
            } catch (IllegalArgumentException e) {
                // fall through
            }
        }
        return failure("The subject must be a user id");
    }

    private static OAuth2TokenValidatorResult failure(String description) {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, description, null));
    }
}
