package com.ridedispatch.user.application;

import com.ridedispatch.common.domain.Ids;
import com.ridedispatch.common.domain.Role;
import com.ridedispatch.common.web.error.ApiException;
import com.ridedispatch.user.domain.Email;
import com.ridedispatch.user.domain.PhoneNumber;
import com.ridedispatch.user.domain.RefreshToken;
import com.ridedispatch.user.domain.User;
import com.ridedispatch.user.domain.Vehicle;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Account and session use cases: sign up, log in, refresh (with rotation and replay detection), log out. */
@Service
public class AuthService {

    /** @param vehicle required for drivers, forbidden for riders */
    public record SignupCommand(Role role, String name, String email, String phone, String password, @Nullable Vehicle vehicle) {

        @Override
        public String toString() {
            return "SignupCommand[role=" + role + ", email=" + email + "]";
        }
    }

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final int REFRESH_TOKEN_BYTES = 32;

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordHasher passwordHasher;
    private final AccessTokenIssuer accessTokenIssuer;
    private final AuthProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    /** Compared against when the email is unknown, so "no such user" costs the same time as "wrong password". */
    private final String timingEqualizerHash;

    public AuthService(
            UserRepository users,
            RefreshTokenRepository refreshTokens,
            PasswordHasher passwordHasher,
            AccessTokenIssuer accessTokenIssuer,
            AuthProperties properties,
            Clock clock) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordHasher = passwordHasher;
        this.accessTokenIssuer = accessTokenIssuer;
        this.properties = properties;
        this.clock = clock;
        this.timingEqualizerHash = passwordHasher.hash(UUID.randomUUID().toString());
    }

    @Transactional
    public User signup(SignupCommand command) {
        if (!command.role().isSelfSignup()) {
            // Service roles (DISPATCHER) come only from client credentials and OPERATOR accounts are provisioned
            // (ensureOperator), never created from a signup form.
            throw new ApiException(UserErrorCode.INVALID_ROLE, "Accounts can only be created as RIDER or DRIVER.");
        }
        if ((command.role() == Role.DRIVER) != (command.vehicle() != null)) {
            throw new ApiException(UserErrorCode.INVALID_VEHICLE, command.role() == Role.DRIVER
                    ? "Drivers must register a vehicle (type and plate)."
                    : "Riders cannot register a vehicle.");
        }
        User user = new User(
                Ids.newId(clock),
                command.role(),
                command.name(),
                new Email(command.email()),
                new PhoneNumber(command.phone()),
                passwordHasher.hash(command.password()),
                clock.instant(),
                command.vehicle());
        try {
            users.insert(user);
        } catch (DuplicateUserException e) {
            // Unique indexes are the source of truth, so two concurrent signups with one email cannot both win.
            // (Revealing that an email is registered is an accepted signup-UX trade-off; login reveals nothing.)
            throw switch (e.field()) {
                case EMAIL -> new ApiException(UserErrorCode.EMAIL_TAKEN, "An account with this email already exists.");
                case PHONE -> new ApiException(UserErrorCode.PHONE_TAKEN, "An account with this phone number already exists.");
                case PLATE -> new ApiException(UserErrorCode.PLATE_TAKEN, "This vehicle is already registered to a driver.");
            };
        }
        log.info("Signed up {}", user);
        return user;
    }

    /**
     * Provisions an operator account if none exists with that email. Idempotent and safe when several instances
     * start at once (the unique index decides). An existing account is never modified, whatever its role.
     *
     * @return whether an account was created
     */
    @Transactional
    public boolean ensureOperator(String name, String email, String phone, String password) {
        Email address = new Email(email);
        Optional<User> existing = users.findByEmail(address);
        if (existing.isPresent()) {
            if (existing.get().role() != Role.OPERATOR) {
                log.warn("Operator bootstrap skipped: {} belongs to a {} account", address, existing.get().role());
            }
            return false;
        }
        User operator = new User(Ids.newId(clock), Role.OPERATOR, name, address, new PhoneNumber(phone),
                passwordHasher.hash(password), clock.instant(), null);
        try {
            users.insert(operator);
        } catch (DuplicateUserException e) {
            return false;   // another instance won the race
        }
        log.info("Provisioned operator account {}", operator);
        return true;
    }

    @Transactional
    public TokenPair login(String email, String password) {
        Optional<User> user = parseEmail(email).flatMap(users::findByEmail);
        if (user.isEmpty()) {
            passwordHasher.matches(password, timingEqualizerHash);
            throw invalidCredentials();
        }
        if (!passwordHasher.matches(password, user.get().passwordHash())) {
            throw invalidCredentials();
        }
        Instant now = clock.instant();
        return issueTokens(user.get(), Ids.newId(clock), now.plus(properties.sessionMaxLifetime()), now, null);
    }

    @Transactional
    public RefreshOutcome refresh(String rawRefreshToken) {
        Optional<RefreshToken> found = refreshTokens.findByHashForUpdate(sha256Hex(rawRefreshToken));
        if (found.isEmpty()) {
            return new RefreshOutcome.Rejected(RefreshOutcome.Reason.UNKNOWN);
        }
        RefreshToken token = found.get();
        Instant now = clock.instant();
        switch (token.statusAt(now)) {
            case REVOKED -> {
                int revoked = refreshTokens.revokeFamily(token.familyId(), now);
                log.warn("Refresh token replay detected for user {} (family {}): revoked {} active token(s)",
                        token.userId(), token.familyId(), revoked);
                return new RefreshOutcome.Rejected(RefreshOutcome.Reason.REPLAYED);
            }
            case EXPIRED -> {
                return new RefreshOutcome.Rejected(RefreshOutcome.Reason.EXPIRED);
            }
            case ACTIVE -> {
                Optional<User> user = users.findById(token.userId());
                if (user.isEmpty()) {
                    return new RefreshOutcome.Rejected(RefreshOutcome.Reason.UNKNOWN);
                }
                TokenPair pair = issueTokens(user.get(), token.familyId(), token.familyExpiresAt(), now, token.id());
                return new RefreshOutcome.Rotated(pair);
            }
        }
        throw new IllegalStateException("unreachable");
    }

    /** Ends the session the token belongs to. Idempotent: unknown or already-revoked tokens are not an error. */
    @Transactional
    public void logout(String rawRefreshToken) {
        refreshTokens.findByHashForUpdate(sha256Hex(rawRefreshToken))
                .ifPresent(token -> refreshTokens.revokeFamily(token.familyId(), clock.instant()));
    }

    @Transactional(readOnly = true)
    public User me(UUID userId) {
        return users.findById(userId)
                .orElseThrow(() -> new ApiException(UserErrorCode.USER_NOT_FOUND, "The account no longer exists."));
    }

    /** Removes refresh tokens of sessions that ended more than a day ago. */
    @Transactional
    public int purgeExpiredSessions() {
        return refreshTokens.deleteFamiliesExpiredBefore(clock.instant().minus(Duration.ofDays(1)));
    }

    /**
     * Issues an access token plus a new refresh token in {@code familyId}.
     *
     * @param rotatedTokenId the token being exchanged (row-locked by the caller), or {@code null} on login. It is
     *                       revoked and linked to its successor, so each family has exactly one active token.
     */
    private TokenPair issueTokens(
            User user, UUID familyId, Instant familyExpiresAt, Instant now, @Nullable UUID rotatedTokenId) {
        if (!now.isBefore(familyExpiresAt)) {
            throw new IllegalStateException("session already ended");
        }
        String rawRefreshToken = newRefreshToken();
        Instant expiresAt = min(now.plus(properties.refreshTokenTtl()), familyExpiresAt);
        RefreshToken next = new RefreshToken(
                Ids.newId(clock), user.id(), familyId, sha256Hex(rawRefreshToken), now, expiresAt, familyExpiresAt, null, null);
        refreshTokens.insert(next);
        if (rotatedTokenId != null) {
            refreshTokens.markRotated(rotatedTokenId, now, next.id());
        }

        AccessTokenIssuer.AccessToken access = accessTokenIssuer.issue(user);
        return new TokenPair(access.value(), access.expiresIn(), rawRefreshToken, Duration.between(now, expiresAt));
    }

    private String newRefreshToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory in every JRE", e);
        }
    }

    private static Optional<Email> parseEmail(String raw) {
        try {
            return Optional.of(new Email(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static ApiException invalidCredentials() {
        // One message for unknown email and wrong password: no account enumeration through login.
        return new ApiException(UserErrorCode.INVALID_CREDENTIALS, "Email or password is incorrect.");
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }
}
