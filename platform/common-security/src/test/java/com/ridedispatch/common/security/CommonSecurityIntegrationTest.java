package com.ridedispatch.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.jwt.test.JwksTestServer;
import com.ridedispatch.common.jwt.test.TestJwtIssuer;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest(classes = SecurityTestApplication.class)
@AutoConfigureMockMvc
class CommonSecurityIntegrationTest {

    private static final TestJwtIssuer ISSUER = new TestJwtIssuer();
    private static final JwksTestServer JWKS = JwksTestServer.serving(ISSUER);
    private static final UUID USER = UUID.randomUUID();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rd.security.jwt.jwk-set-uri", () -> JWKS.uri().toString());
        registry.add("rd.security.jwt.public-paths", () -> "/public/**,/actuator/health/**");
    }

    @AfterAll
    static void stopJwks() {
        JWKS.close();
    }

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private ApplicationContext context;

    private MvcTestResult getMe(String token) {
        return mvc.get().uri("/probe/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    @Test
    void validTokenAuthenticatesAndResolvesTheUser() {
        MvcTestResult result = getMe(ISSUER.token(USER, "RIDER"));

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.id").isEqualTo(USER.toString());
        assertThat(result).bodyJson().extractingPath("$.roles").asArray().containsExactly("RIDER");
    }

    @Test
    void vehicleTypeClaimIsExposedAndForeignValuesIgnored() {
        assertThat(getMe(ISSUER.token(USER, c -> c.claim("roles", List.of("DRIVER")).claim("vehicle_type", "XL"))))
                .bodyJson().extractingPath("$.vehicleType").isEqualTo("XL");
        assertThat(getMe(ISSUER.token(USER, c -> c.claim("roles", List.of("DRIVER")).claim("vehicle_type", "SPACESHIP"))))
                .bodyJson().extractingPath("$.vehicleType").isEqualTo("none");
        assertThat(getMe(ISSUER.token(USER, "RIDER"))).bodyJson().extractingPath("$.vehicleType").isEqualTo("none");
    }

    @Test
    void missingTokenIs401ProblemWithBearerChallenge() {
        MvcTestResult result = mvc.get().uri("/probe/me").exchange();

        assertThat(result).hasStatus(401).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("UNAUTHORIZED");
        assertThat(result).bodyJson().extractingPath("$.instance").isEqualTo("/probe/me");
    }

    @Test
    void tokenSignedByAnotherKeyIsRejected() {
        String forged = new TestJwtIssuer(/* same kid would be worse, a new key is enough */).token(USER, "RIDER");
        assertThat(getMe(forged)).hasStatus(401);
    }

    @Test
    void forgedTokenReusingTheTrustedKeyIdIsRejected() {
        // Attacker knows the real 'kid' from the public JWKS but signs with their own key.
        String kid = ISSUER.publicJwks().getKeys().getFirst().getKeyID();
        String forged = new TestJwtIssuer(kid).token(USER, "RIDER");
        assertThat(getMe(forged)).hasStatus(401);
    }

    @Test
    void expiredTokenIsRejected() {
        String expired = ISSUER.token(USER, c -> c
                .issuedAt(Instant.now().minusSeconds(3600))
                .notBefore(Instant.now().minusSeconds(3600))
                .expiresAt(Instant.now().minusSeconds(120)));   // beyond the 60 s clock-skew allowance
        MvcTestResult result = getMe(expired);
        assertThat(result).hasStatus(401);
        assertThat(result).headers().containsHeader(HttpHeaders.WWW_AUTHENTICATE);
        assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).contains("invalid_token");
    }

    @Test
    void wrongAudienceIsRejected() {
        assertThat(getMe(ISSUER.token(USER, c -> c.audience(List.of("some-other-api"))))).hasStatus(401);
    }

    @Test
    void wrongIssuerIsRejected() {
        assertThat(getMe(ISSUER.token(USER, c -> c.issuer("https://evil.example")))).hasStatus(401);
    }

    @Test
    void nonUuidSubjectIsRejectedNotA500() {
        assertThat(getMe(ISSUER.token(USER, c -> c.subject("admin")))).hasStatus(401);
    }

    @Test
    void malformedTokenIsRejected() {
        assertThat(getMe("not-a-jwt")).hasStatus(401);
    }

    @Test
    void unknownRolesInTheTokenAreIgnored() {
        MvcTestResult result = getMe(ISSUER.token(USER, "RIDER", "ADMIN", "ROOT"));
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.roles").asArray().containsExactly("RIDER");
    }

    @Test
    void roleRulesAreEnforcedWith403Problem() {
        MvcTestResult asDriver = mvc.post().uri("/probe/rides")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ISSUER.token(USER, "DRIVER")).exchange();
        assertThat(asDriver).hasStatus(403).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(asDriver).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");

        MvcTestResult asRider = mvc.post().uri("/probe/rides")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ISSUER.token(USER, "RIDER")).exchange();
        // POST without a CSRF token succeeds: CSRF protection is off because no cookies are used.
        assertThat(asRider).hasStatusOk().hasBodyTextEqualTo("created");
    }

    @Test
    void protectedResourceMetadataIsPublicAndTruthful() {
        MvcTestResult result = mvc.get().uri("/.well-known/oauth-protected-resource").exchange();
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.bearer_methods_supported").asArray().containsExactly("header");
        assertThat(result).bodyJson().extractingPath("$.tls_client_certificate_bound_access_tokens").isEqualTo(false);
    }

    @Test
    void publicPathsNeedNoToken() {
        assertThat(mvc.get().uri("/public/ping").exchange()).hasStatusOk().hasBodyTextEqualTo("pong");
    }

    @Test
    void isStatelessNoSessionCookie() {
        MvcTestResult result = getMe(ISSUER.token(USER, "RIDER"));
        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void bootDefaultsBackOff() {
        assertThat(context.getBeansOfType(SecurityFilterChain.class)).hasSize(1).containsKey("rdSecurityFilterChain");
        assertThat(context.getBeansOfType(UserDetailsService.class)).isEmpty();
    }

    @Test
    void picksUpRotatedKeysWithoutRestart() {
        TestJwtIssuer rotated = new TestJwtIssuer();
        com.nimbusds.jose.jwk.JWKSet both = new com.nimbusds.jose.jwk.JWKSet(List.of(
                ISSUER.publicJwks().getKeys().getFirst(), rotated.publicJwks().getKeys().getFirst()));
        JWKS.serve(both);
        try {
            assertThat(getMe(rotated.token(USER, "RIDER"))).hasStatusOk();
            assertThat(getMe(ISSUER.token(USER, "RIDER"))).as("previous key still accepted").hasStatusOk();
        } finally {
            JWKS.serve(ISSUER.publicJwks());
        }
    }
}
