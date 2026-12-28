package com.ridedispatch.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.ridedispatch.common.domain.Role;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class DomainValueObjectsTest {

    private static final Instant T0 = Instant.parse("2026-12-28T10:00:00Z");

    @Test
    void emailIsNormalizedForCaseInsensitiveUniqueness() {
        assertThat(new Email("  Om.J@Example.COM ")).isEqualTo(new Email("om.j@example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "plain", "a@b", "a b@c.com", "@c.com", "a@@c.com"})
    void rejectsMalformedEmails(String raw) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Email(raw));
    }

    @Test
    void rejectsOverlongEmail() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Email("a".repeat(250) + "@x.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"+919812345678", "+14155550123", "+4420794600"})
    void acceptsE164Phones(String raw) {
        assertThat(new PhoneNumber(raw).value()).isEqualTo(raw);
    }

    @ParameterizedTest
    @ValueSource(strings = {"9812345678", "+0123456789", "+91 98123 45678", "+1234567", "+1234567890123456"})
    void rejectsNonE164Phones(String raw) {
        assertThatIllegalArgumentException().isThrownBy(() -> new PhoneNumber(raw));
    }

    @Test
    void userToStringNeverContainsThePasswordHash() {
        User user = new User(UUID.randomUUID(), Role.RIDER, " Om ", new Email("om@example.com"),
                new PhoneNumber("+919812345678"), "{bcrypt}$2a$10$secret", T0);
        assertThat(user.toString()).doesNotContain("secret").doesNotContain("bcrypt");
        assertThat(user.name()).isEqualTo("Om");
    }

    @Test
    void userNameMustNotBeBlank() {
        assertThatIllegalArgumentException().isThrownBy(() -> new User(UUID.randomUUID(), Role.RIDER, "  ",
                new Email("om@example.com"), new PhoneNumber("+919812345678"), "h", T0));
    }

    @Test
    void refreshTokenStatusFollowsRevocationThenExpiry() {
        RefreshToken active = token(T0.plusSeconds(60), null);
        assertThat(active.statusAt(T0)).isEqualTo(RefreshToken.Status.ACTIVE);
        assertThat(active.statusAt(T0.plusSeconds(60))).as("expiry is exclusive").isEqualTo(RefreshToken.Status.EXPIRED);
        assertThat(token(T0.plusSeconds(60), T0).statusAt(T0.plusSeconds(120)))
                .as("revoked wins over expired: a replay must be detected even after expiry")
                .isEqualTo(RefreshToken.Status.REVOKED);
    }

    @Test
    void refreshTokenCannotOutliveItsFamily() {
        assertThatIllegalArgumentException().isThrownBy(() -> new RefreshToken(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "h", T0, T0.plusSeconds(10), T0.plusSeconds(5), null, null));
    }

    private static RefreshToken token(Instant expiresAt, Instant revokedAt) {
        return new RefreshToken(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "h", T0, expiresAt,
                expiresAt.plusSeconds(3600), revokedAt, null);
    }
}
