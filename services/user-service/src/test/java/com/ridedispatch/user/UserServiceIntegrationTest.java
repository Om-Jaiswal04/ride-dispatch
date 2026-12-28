package com.ridedispatch.user;

import static com.ridedispatch.common.test.HttpTestClient.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.jwt.RdJwtValidators;
import com.ridedispatch.common.test.HttpTestClient;
import com.ridedispatch.common.test.HttpTestClient.Response;
import com.ridedispatch.common.test.MutableClock;
import com.ridedispatch.common.test.PostgresContainerConfig;
import com.ridedispatch.user.application.AuthService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;

/**
 * Runs the real service (random port, real Postgres, real HTTP) and verifies the auth contract end to end,
 * including the races that matter: concurrent signups and concurrent refreshes with one token.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "rd.auth.signing-key.ephemeral=true",
        "rd.auth.purge.enabled=false",
        "rd.auth.clients[0].id=dispatch-service",
        "rd.auth.clients[0].secret={noop}s3cret:with/specials",
        "rd.auth.clients[0].roles=DISPATCHER",
        "rd.auth.bootstrap-operator.name=Ops Test",
        "rd.auth.bootstrap-operator.email=ops@ride-dispatch.test",
        "rd.auth.bootstrap-operator.phone=+919000000009",
        "rd.auth.bootstrap-operator.password=ops-test-password"})
@Import({PostgresContainerConfig.class, UserServiceIntegrationTest.ClockConfig.class})
class UserServiceIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return MutableClock.startingNow();
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MutableClock clock;

    @Autowired
    private AuthService authService;

    @Autowired
    private JdbcClient jdbc;


    private HttpTestClient http;

    @BeforeEach
    void setUp() {
        // Shared context: put the clock back to real time, which is what the JWT validators compare against.
        clock.set(Instant.now());
        http = new HttpTestClient(port);
    }

    // ---------------------------------------------------------------- signup

    @Test
    void signupReturns201WithProfileAndNoSecrets() {
        String email = uniqueEmail();
        Response r = signup("RIDER", email, uniquePhone(), "correct-horse-battery");

        assertThat(r.status()).isEqualTo(201);
        assertThat(r.header("Location")).isEqualTo("/api/v1/users/me");
        assertThat(r.text("role")).isEqualTo("RIDER");
        assertThat(r.text("email")).isEqualTo(email);
        assertThat(UUID.fromString(r.text("id")).version()).isEqualTo(7);
        assertThat(r.raw().body()).doesNotContainIgnoringCase("password").doesNotContain("bcrypt");
        String storedHash = jdbc.sql("SELECT password_hash FROM users WHERE email = :e").param("e", email).query(String.class).single();
        assertThat(storedHash).startsWith("{bcrypt}$2");
    }

    @Test
    void emailUniquenessIsCaseInsensitive() {
        String email = uniqueEmail();
        assertThat(signup("RIDER", email, uniquePhone(), "correct-horse-battery").status()).isEqualTo(201);

        Response dup = signup("DRIVER", email.toUpperCase(), uniquePhone(), "correct-horse-battery");

        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.text("code")).isEqualTo("EMAIL_TAKEN");
    }

    @Test
    void phoneUniquenessIsEnforced() {
        String phone = uniquePhone();
        assertThat(signup("RIDER", uniqueEmail(), phone, "correct-horse-battery").status()).isEqualTo(201);

        Response dup = signup("RIDER", uniqueEmail(), phone, "correct-horse-battery");

        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.text("code")).isEqualTo("PHONE_TAKEN");
    }

    @Test
    void invalidSignupListsEveryProblem() {
        Response r = http.post("/api/v1/auth/signup", Map.of("role", "RIDER", "name", "Om", "email", "nope",
                "phone", "12345", "password", "short"), null);

        assertThat(r.status()).isEqualTo(400);
        assertThat(r.text("code")).isEqualTo("VALIDATION_FAILED");
        List<String> fields = new ArrayList<>();
        r.body().path("errors").forEach(e -> fields.add(e.path("field").asString()));
        assertThat(fields).containsExactly("email", "password", "phone");
    }

    @Test
    void driversMustRegisterAVehicleAndRidersMustNot() {
        Response noVehicle = http.post("/api/v1/auth/signup", Map.of("role", "DRIVER", "name", "D", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery"), null);
        assertThat(noVehicle.status()).isEqualTo(400);
        assertThat(noVehicle.text("code")).isEqualTo("INVALID_VEHICLE");

        Response riderWithCar = http.post("/api/v1/auth/signup", Map.of("role", "RIDER", "name", "R", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery",
                "vehicle", Map.of("type", "ECONOMY", "plate", uniquePlate())), null);
        assertThat(riderWithCar.status()).isEqualTo(400);
        assertThat(riderWithCar.text("code")).isEqualTo("INVALID_VEHICLE");

        Response badPlate = http.post("/api/v1/auth/signup", Map.of("role", "DRIVER", "name", "D", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery",
                "vehicle", Map.of("type", "ECONOMY", "plate", "!!")), null);
        assertThat(badPlate.text("code")).isEqualTo("INVALID_VEHICLE");
    }

    @Test
    void aVehicleCanBelongToOnlyOneDriverAndPlatesAreNormalized() {
        String plate = uniquePlate();
        Response first = http.post("/api/v1/auth/signup", Map.of("role", "DRIVER", "name", "D1", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery",
                "vehicle", Map.of("type", "XL", "plate", plate.substring(0, 4).toLowerCase() + " " + plate.substring(4))), null);
        assertThat(first.status()).isEqualTo(201);
        assertThat(first.body().path("vehicle").path("plate").asString()).isEqualTo(plate);
        assertThat(first.body().path("vehicle").path("type").asString()).isEqualTo("XL");

        Response second = http.post("/api/v1/auth/signup", Map.of("role", "DRIVER", "name", "D2", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery",
                "vehicle", Map.of("type", "ECONOMY", "plate", plate)), null);
        assertThat(second.status()).isEqualTo(409);
        assertThat(second.text("code")).isEqualTo("PLATE_TAKEN");
    }

    @Test
    void serviceRolesCannotBeObtainedBySigningUp() {
        Response r = http.post("/api/v1/auth/signup", Map.of("role", "DISPATCHER", "name", "Mallory", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery"), null);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.text("code")).isEqualTo("INVALID_ROLE");
    }

    @Test
    void operatorsCannotSignUpButTheBootstrappedOperatorCanLogIn() {
        Response signup = http.post("/api/v1/auth/signup", Map.of("role", "OPERATOR", "name", "Mallory", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery"), null);
        assertThat(signup.status()).isEqualTo(400);
        assertThat(signup.text("code")).isEqualTo("INVALID_ROLE");

        Response login = login("ops@ride-dispatch.test", "ops-test-password");
        assertThat(login.status()).isEqualTo(200);
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(http.url("/.well-known/jwks.json")).build();
        decoder.setJwtValidator(RdJwtValidators.create("https://user-service.ride-dispatch.internal", "ride-dispatch"));
        Jwt jwt = decoder.decode(login.text("access_token"));
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("OPERATOR");
        assertThat(jwt.hasClaim("vehicle_type")).isFalse();

        assertThat(authService.ensureOperator("Ops Test", "ops@ride-dispatch.test", "+919000000009", "another-password"))
                .as("idempotent: an existing account is left alone").isFalse();
        assertThat(login("ops@ride-dispatch.test", "ops-test-password").status()).isEqualTo(200);
        String riderEmail = uniqueEmail();
        http.post("/api/v1/auth/signup", Map.of("role", "RIDER", "name", "Riya", "email", riderEmail, "phone", uniquePhone(),
                "password", "correct-horse-battery"), null);
        assertThat(authService.ensureOperator("Ops", riderEmail, uniquePhone(), "ops-test-password"))
                .as("never promotes an existing rider").isFalse();
        assertThat(jdbc.sql("SELECT role FROM users WHERE email = ?").param(riderEmail).query(String.class).single()).isEqualTo("RIDER");
    }

    @Test
    void unknownRoleIsRejectedAsMalformed() {
        Response r = http.post("/api/v1/auth/signup", Map.of("role", "ADMIN", "name", "Om", "email", uniqueEmail(),
                "phone", uniquePhone(), "password", "correct-horse-battery"), null);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.text("code")).isEqualTo("MALFORMED_REQUEST");
    }

    @Test
    void passwordsLongerThanBcryptCanHashAreRejected() {
        Response r = signup("RIDER", uniqueEmail(), uniquePhone(), "é".repeat(40));   // 40 chars, 80 bytes
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body().path("errors").get(0).path("field").asString()).isEqualTo("password");
    }

    @Test
    void concurrentSignupsWithOneEmailCreateExactlyOneAccount() throws Exception {
        String email = uniqueEmail();
        List<Integer> statuses = runConcurrently(8, i -> signup("RIDER", email, uniquePhone(), "correct-horse-battery").status());

        assertThat(statuses).containsOnly(201, 409);
        assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM users WHERE email = :e").param("e", email).query(Long.class).single()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- login & tokens

    @Test
    void loginIssuesTokensVerifiableThroughThePublicJwks() {
        String email = uniqueEmail();
        String userId = signup("DRIVER", email, uniquePhone(), "correct-horse-battery").text("id");

        Response login = login(email, "correct-horse-battery");

        assertThat(login.status()).isEqualTo(200);
        assertThat(login.header("Cache-Control")).isEqualTo("no-store");
        assertThat(login.text("token_type")).isEqualTo("Bearer");
        assertThat(login.body().path("expires_in").asLong()).isEqualTo(900);
        assertThat(login.body().path("refresh_token_expires_in").asLong()).isEqualTo(Duration.ofDays(7).toSeconds());

        // Verify exactly like another service would: fetch the JWKS over HTTP, apply the shared validators.
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(http.url("/.well-known/jwks.json")).build();
        decoder.setJwtValidator(RdJwtValidators.create("https://user-service.ride-dispatch.internal", "ride-dispatch"));
        Jwt jwt = decoder.decode(login.text("access_token"));

        assertThat(jwt.getSubject()).isEqualTo(userId);
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("DRIVER");
        assertThat(jwt.getClaimAsString("vehicle_type")).isEqualTo("PREMIUM");
        assertThat(jwt.getAudience()).containsExactly("ride-dispatch");
        assertThat(jwt.getIssuer().toString()).isEqualTo("https://user-service.ride-dispatch.internal");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));
        assertThat(jwt.getId()).isNotBlank();
        String jwksKid = http.get("/.well-known/jwks.json", null).body().path("keys").get(0).path("kid").asString();
        assertThat(jwt.getHeaders()).containsEntry("kid", jwksKid).containsEntry("alg", "RS256");
    }

    @Test
    void wrongPasswordAndUnknownEmailAreIndistinguishable() {
        String email = uniqueEmail();
        signup("RIDER", email, uniquePhone(), "correct-horse-battery");

        Response wrongPassword = login(email, "wrong-password-123");
        Response unknownEmail = login(uniqueEmail(), "wrong-password-123");

        assertThat(wrongPassword.status()).isEqualTo(401);
        assertThat(unknownEmail.status()).isEqualTo(401);
        assertThat(wrongPassword.text("code")).isEqualTo(unknownEmail.text("code")).isEqualTo("INVALID_CREDENTIALS");
        assertThat(wrongPassword.text("detail")).isEqualTo(unknownEmail.text("detail"));
    }

    @Test
    void loginEmailIsCaseInsensitive() {
        String email = uniqueEmail();
        signup("RIDER", email, uniquePhone(), "correct-horse-battery");
        assertThat(login(email.toUpperCase(), "correct-horse-battery").status()).isEqualTo(200);
    }

    @Test
    void meRequiresATokenAndReturnsTheCaller() {
        String email = uniqueEmail();
        signup("RIDER", email, uniquePhone(), "correct-horse-battery");
        String token = login(email, "correct-horse-battery").text("access_token");

        assertThat(http.get("/api/v1/users/me", null).status()).isEqualTo(401);
        Response me = http.get("/api/v1/users/me", token);
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.text("email")).isEqualTo(email);
    }

    // ---------------------------------------------------------------- refresh rotation

    @Test
    void refreshRotatesAndAReplayRevokesTheWholeSession() {
        String r1 = loginNewUser().text("refresh_token");

        Response rotated = refresh(r1);
        assertThat(rotated.status()).isEqualTo(200);
        String r2 = rotated.text("refresh_token");
        assertThat(r2).isNotEqualTo(r1);
        assertThat(rotated.text("access_token")).isNotBlank();

        Response replay = refresh(r1);
        assertThat(replay.status()).isEqualTo(401);
        assertThat(replay.text("code")).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(refresh(r2).status()).as("legitimate successor is revoked too after a replay").isEqualTo(401);
    }

    @Test
    void rotatedTokensAreLinkedToTheirSuccessorForAudit() {
        String r1 = loginNewUser().text("refresh_token");
        refresh(r1);
        Map<String, Object> row = jdbc.sql("SELECT revoked_at, replaced_by FROM refresh_tokens WHERE token_hash = encode(sha256(convert_to(:t, 'UTF8')), 'hex')")
                .param("t", r1).query().singleRow();
        assertThat(row.get("revoked_at")).isNotNull();
        assertThat(row.get("replaced_by")).isNotNull();
    }

    @Test
    void concurrentRefreshesWithOneTokenNeverMintTwoSessions() throws Exception {
        String r1 = loginNewUser().text("refresh_token");

        List<Response> results = runConcurrently(6, i -> refresh(r1));

        List<Response> ok = results.stream().filter(r -> r.status() == 200).toList();
        assertThat(ok).hasSize(1);
        assertThat(results).filteredOn(r -> r.status() != 200).allSatisfy(r -> assertThat(r.status()).isEqualTo(401));
        // The others were replays, so the session is revoked: strict RFC 9700 behavior.
        assertThat(refresh(ok.getFirst().text("refresh_token")).status()).isEqualTo(401);
    }

    @Test
    void refreshTokenExpiresAfterItsSlidingLifetime() {
        String r1 = loginNewUser().text("refresh_token");
        clock.advance(Duration.ofDays(7).plusSeconds(1));
        assertThat(refresh(r1).status()).isEqualTo(401);
    }

    @Test
    void refreshingCannotExtendASessionBeyondItsMaximumLifetime() {
        String token = loginNewUser().text("refresh_token");
        for (int i = 1; i <= 4; i++) {          // day 6, 12, 18, 24
            clock.advance(Duration.ofDays(6));
            Response r = refresh(token);
            assertThat(r.status()).as("refresh on day %d", i * 6).isEqualTo(200);
            token = r.text("refresh_token");
            if (i == 4) {
                assertThat(r.body().path("refresh_token_expires_in").asLong())
                        .as("capped by the 30-day session, not the 7-day sliding window")
                        .isEqualTo(Duration.ofDays(6).toSeconds());
            }
        }
        clock.advance(Duration.ofDays(6));      // day 30: the session is over
        assertThat(refresh(token).status()).isEqualTo(401);
    }

    @Test
    void logoutEndsTheSessionAndIsIdempotent() {
        String r1 = loginNewUser().text("refresh_token");

        assertThat(http.post("/api/v1/auth/logout", Map.of("refreshToken", r1), null).status()).isEqualTo(204);
        assertThat(refresh(r1).status()).isEqualTo(401);
        assertThat(http.post("/api/v1/auth/logout", Map.of("refreshToken", r1), null).status()).isEqualTo(204);
        assertThat(http.post("/api/v1/auth/logout", Map.of("refreshToken", "never-issued"), null).status()).isEqualTo(204);
    }

    @Test
    void purgeDeletesTokensOfLongExpiredSessions() {
        String email = uniqueEmail();
        signup("RIDER", email, uniquePhone(), "correct-horse-battery");
        login(email, "correct-horse-battery");
        clock.advance(Duration.ofDays(32));

        assertThat(authService.purgeExpiredSessions()).isGreaterThanOrEqualTo(1);
        long remaining = jdbc.sql("""
                SELECT count(*) FROM refresh_tokens t JOIN users u ON u.id = t.user_id WHERE u.email = :e""")
                .param("e", email).query(Long.class).single();
        assertThat(remaining).isZero();
    }

    // ---------------------------------------------------------------- service tokens (client credentials)

    private static String basic(String id, String secret) {
        String pair = java.net.URLEncoder.encode(id, java.nio.charset.StandardCharsets.UTF_8) + ":"
                + java.net.URLEncoder.encode(secret, java.nio.charset.StandardCharsets.UTF_8);
        return "Basic " + java.util.Base64.getEncoder().encodeToString(pair.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void serviceClientsGetADispatcherTokenViaClientCredentials() {
        Response r = http.postForm("/api/v1/auth/token", Map.of("grant_type", "client_credentials"),
                Map.of("Authorization", basic("dispatch-service", "s3cret:with/specials")));

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.header("Cache-Control")).isEqualTo("no-store");
        assertThat(r.text("token_type")).isEqualTo("Bearer");
        assertThat(r.body().has("refresh_token")).as("client credentials never get refresh tokens").isFalse();

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(http.url("/.well-known/jwks.json")).build();
        decoder.setJwtValidator(RdJwtValidators.create("https://user-service.ride-dispatch.internal", "ride-dispatch"));
        Jwt jwt = decoder.decode(r.text("access_token"));
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("DISPATCHER");
        assertThat(jwt.getClaimAsString("client_id")).isEqualTo("dispatch-service");
        assertThat(UUID.fromString(jwt.getSubject())).as("stable per client").isEqualTo(
                UUID.nameUUIDFromBytes("service-client:dispatch-service".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void clientSecretPostIsAcceptedToo() {
        Response r = http.postForm("/api/v1/auth/token", Map.of("grant_type", "client_credentials",
                "client_id", "dispatch-service", "client_secret", "s3cret:with/specials"), Map.of());
        assertThat(r.status()).isEqualTo(200);
    }

    @Test
    void badClientCredentialsAreRejectedPerRfc6749() {
        Response wrongSecret = http.postForm("/api/v1/auth/token", Map.of("grant_type", "client_credentials"),
                Map.of("Authorization", basic("dispatch-service", "nope")));
        assertThat(wrongSecret.status()).isEqualTo(401);
        assertThat(wrongSecret.text("error")).isEqualTo("invalid_client");
        assertThat(wrongSecret.header("WWW-Authenticate")).startsWith("Basic");

        Response unknown = http.postForm("/api/v1/auth/token", Map.of("grant_type", "client_credentials"),
                Map.of("Authorization", basic("evil-service", "nope")));
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(unknown.raw().body()).isEqualTo(wrongSecret.raw().body());

        assertThat(http.postForm("/api/v1/auth/token", Map.of("grant_type", "client_credentials"), Map.of()).status()).isEqualTo(401);
        Response password = http.postForm("/api/v1/auth/token", Map.of("grant_type", "password"),
                Map.of("Authorization", basic("dispatch-service", "s3cret:with/specials")));
        assertThat(password.status()).isEqualTo(400);
        assertThat(password.text("error")).isEqualTo("unsupported_grant_type");
    }

    // ---------------------------------------------------------------- JWKS & ops endpoints

    @Test
    void jwksPublishesOnlyThePublicKeyAndIsCacheable() {
        Response r = http.get("/.well-known/jwks.json", null);

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.header("Cache-Control")).isEqualTo("max-age=300, public");
        JsonNode key = r.body().path("keys").get(0);
        assertThat(key.path("kty").asString()).isEqualTo("RSA");
        assertThat(key.path("use").asString()).isEqualTo("sig");
        assertThat(key.has("n") && key.has("e") && key.has("kid")).isTrue();
        for (String privatePart : List.of("d", "p", "q", "dp", "dq", "qi")) {
            assertThat(key.has(privatePart)).as("private parameter %s must never be published", privatePart).isFalse();
        }
    }

    @Test
    void operationalEndpointsArePublic() {
        assertThat(http.get("/actuator/health", null).status()).isEqualTo(200);
        assertThat(http.get("/actuator/health/readiness", null).status()).isEqualTo(200);
        Response prometheus = http.get("/actuator/prometheus", null);
        assertThat(prometheus.status()).isEqualTo(200);
        assertThat(prometheus.raw().body()).contains("application=\"user-service\"");
    }

    // ---------------------------------------------------------------- helpers

    private Response loginNewUser() {
        String email = uniqueEmail();
        signup("RIDER", email, uniquePhone(), "correct-horse-battery");
        Response login = login(email, "correct-horse-battery");
        assertThat(login.status()).isEqualTo(200);
        return login;
    }

    /** Drivers automatically get a vehicle with a unique plate. */
    private Response signup(String role, String email, String phone, String password) {
        Map<String, Object> body = new java.util.HashMap<>(
                Map.of("role", role, "name", "Test User", "email", email, "phone", phone, "password", password));
        if (role.equals("DRIVER")) {
            body.put("vehicle", Map.of("type", "PREMIUM", "plate", uniquePlate()));
        }
        return http.post("/api/v1/auth/signup", body, null);
    }

    private static String uniquePlate() {
        return "KA" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    }

    private Response login(String email, String password) {
        return http.post("/api/v1/auth/login", Map.of("email", email, "password", password), null);
    }

    private Response refresh(String refreshToken) {
        return http.post("/api/v1/auth/refresh", Map.of("refreshToken", refreshToken), null);
    }






    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    private static String uniquePhone() {
        long n = Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 9_000_000_000L) + 1_000_000_000L;
        return "+91" + n;
    }

}
