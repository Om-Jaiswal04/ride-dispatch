package com.ridedispatch.user.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.ridedispatch.user.application.AccessTokenIssuer;
import com.ridedispatch.user.application.ServiceTokenService;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * OAuth2 token endpoint for the client-credentials grant. Speaks RFC 6749 exactly (form-encoded request, JSON response,
 * {@code {"error": ...}} bodies) so standard OAuth client libraries work against it — the one endpoint that does not
 * use Problem Details.
 */
@RestController
class ServiceTokenController {

    record TokenResponse(@JsonProperty("access_token") String accessToken, @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn) {
    }

    private final ServiceTokenService tokens;

    ServiceTokenController(ServiceTokenService tokens) {
        this.tokens = tokens;
    }

    @PostMapping(path = "/api/v1/auth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> token(
            @RequestParam(name = "grant_type", required = false) @Nullable String grantType,
            @RequestParam(name = "client_id", required = false) @Nullable String formClientId,
            @RequestParam(name = "client_secret", required = false) @Nullable String formClientSecret,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) @Nullable String authorization) {
        if (grantType == null) {
            return error(400, "invalid_request", "grant_type is required");
        }
        if (!"client_credentials".equals(grantType)) {
            return error(400, "unsupported_grant_type", "only client_credentials is supported");
        }
        Optional<String[]> credentials = basic(authorization)
                .or(() -> formClientId == null || formClientSecret == null
                        ? Optional.empty() : Optional.of(new String[] {formClientId, formClientSecret}));
        if (credentials.isEmpty()) {
            return invalidClient();
        }
        return tokens.issue(credentials.get()[0], credentials.get()[1])
                .<ResponseEntity<?>>map(ServiceTokenController::ok)
                .orElseGet(ServiceTokenController::invalidClient);
    }

    /** RFC 6749 §2.3.1: client id and secret are form-urlencoded, then joined with ':' and base64-encoded. */
    static Optional<String[]> basic(@Nullable String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            return Optional.empty();
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon <= 0) {
                return Optional.empty();
            }
            return Optional.of(new String[] {
                    URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8),
                    URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8)});
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static ResponseEntity<TokenResponse> ok(AccessTokenIssuer.AccessToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
                .body(new TokenResponse(token.value(), "Bearer", token.expiresIn().toSeconds()));
    }

    private static ResponseEntity<Map<String, String>> invalidClient() {
        return ResponseEntity.status(401).header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"ride-dispatch\"")
                .cacheControl(CacheControl.noStore()).body(Map.of("error", "invalid_client"));
    }

    private static ResponseEntity<Map<String, String>> error(int status, String code, String description) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Map.of("error", code, "error_description", description));
    }
}
