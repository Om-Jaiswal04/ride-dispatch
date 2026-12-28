package com.ridedispatch.user.application;

import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNoException;

import com.ridedispatch.common.domain.Role;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AuthPropertiesTest {

    private static AuthProperties with(AuthProperties.ServiceClient client) {
        return new AuthProperties(Duration.ofMinutes(15), Duration.ofDays(7), Duration.ofDays(30),
                new AuthProperties.SigningKey(null, true), List.of(client), null);
    }

    @Test
    void serviceClientsMayOnlyHoldServiceRoles() {
        assertThatIllegalStateException().isThrownBy(() -> with(new AuthProperties.ServiceClient("x", "{noop}s", Set.of(Role.RIDER))));
        assertThatIllegalStateException().isThrownBy(() -> with(new AuthProperties.ServiceClient("x", "{noop}s", Set.of())));
        assertThatIllegalStateException().as("operators are people")
                .isThrownBy(() -> with(new AuthProperties.ServiceClient("x", "{noop}s", Set.of(Role.OPERATOR))));
        assertThatNoException().isThrownBy(() -> with(new AuthProperties.ServiceClient("x", "{noop}s", Set.of(Role.DISPATCHER))));
    }

    @Test
    void secretsMustCarryAnEncodingPrefix() {
        assertThatIllegalStateException().isThrownBy(() -> with(new AuthProperties.ServiceClient("x", "plaintext", Set.of(Role.DISPATCHER))))
                .withMessageContaining("{bcrypt}");
    }
}
