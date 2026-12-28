package com.ridedispatch.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RetryTest {

    @Test
    void retriesTransientFailuresUntilSuccess() {
        AtomicInteger calls = new AtomicInteger();
        String result = Retry.withBackoff(5, () -> {
            if (calls.incrementAndGet() < 3) {
                throw new ApiClient.ApiException("op", 503, "busy");
            }
            return "ok";
        });
        assertThat(result).isEqualTo("ok");
        assertThat(calls).hasValue(3);
    }

    @Test
    void doesNotRetryClientErrors() {
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> Retry.withBackoff(5, () -> {
            calls.incrementAndGet();
            throw new ApiClient.ApiException("op", 422, "outside area");
        })).isInstanceOf(ApiClient.ApiException.class);
        assertThat(calls).hasValue(1);
    }

    @Test
    void givesUpAfterMaxAttempts() {
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> Retry.withBackoff(3, () -> {
            calls.incrementAndGet();
            throw new ApiClient.ApiException("op", 504, "timeout");
        })).isInstanceOf(ApiClient.ApiException.class);
        assertThat(calls).hasValue(3);
    }

    @Test
    void classifiesStatuses() {
        assertThat(Retry.isTransient(503)).isTrue();
        assertThat(Retry.isTransient(-1)).as("connection failure").isTrue();
        assertThat(Retry.isTransient(401)).isFalse();
    }
}
