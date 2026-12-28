package com.ridedispatch.user.adapter.in.web;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Publishes the public signing key(s) so every resource server can verify tokens without calling us per request. */
@RestController
class JwksController {

    private final Map<String, Object> publicJwks;

    JwksController(RSAKey signingKey) {
        // toPublicJWKSet() strips every private parameter; built once, the key does not change at runtime.
        this.publicJwks = new JWKSet(signingKey).toPublicJWKSet().toJSONObject();
    }

    @GetMapping("/.well-known/jwks.json")
    ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic()).body(publicJwks);
    }
}
