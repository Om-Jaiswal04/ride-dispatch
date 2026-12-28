package com.ridedispatch.common.web.shedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class LoadSheddingFilterTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final LoadSheddingFilter filter = new LoadSheddingFilter(
            new LoadSheddingProperties(true, 2, 1, List.of("/actuator/")), meters);

    private MockHttpServletResponse call(String path, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", path), response, chain);
        return response;
    }

    @Test
    void rejectsRequestsBeyondTheLimitFastAndRecoversWhenCapacityFrees() throws Exception {
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        FilterChain slow = (req, res) -> {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            pool.submit(() -> call("/api/x", slow));
            pool.submit(() -> call("/api/x", slow));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            MockHttpServletResponse rejected = call("/api/x", (req, res) -> { });
            assertThat(rejected.getStatus()).isEqualTo(503);
            assertThat(rejected.getHeader("Retry-After")).isEqualTo("1");
            assertThat(rejected.getContentType()).isEqualTo("application/problem+json");
            assertThat(rejected.getContentAsString()).contains("\"code\":\"SERVICE_UNAVAILABLE\"");
            assertThat(meters.get("rd.http.requests.shed").counter().count()).isEqualTo(1);
            assertThat(meters.get("rd.http.requests.inflight").gauge().value()).isEqualTo(2);

            MockHttpServletResponse health = call("/actuator/health", (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(200));
            assertThat(health.getStatus()).as("health probes are never shed").isEqualTo(200);

            release.countDown();
        }
        assertThat(call("/api/x", (req, res) -> { }).getStatus()).isEqualTo(200);
        assertThat(meters.get("rd.http.requests.inflight").gauge().value()).isZero();
    }

    @Test
    void permitsAreReleasedEvenWhenTheRequestFails() throws Exception {
        FilterChain failing = (req, res) -> {
            throw new IllegalStateException("boom");
        };
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> call("/api/x", failing)).isInstanceOf(IllegalStateException.class).hasMessage("boom");
        }
        assertThat(call("/api/x", (req, res) -> { }).getStatus()).isEqualTo(200);
    }
}
