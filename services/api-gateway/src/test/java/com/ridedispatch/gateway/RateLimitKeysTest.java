package com.ridedispatch.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

class RateLimitKeysTest {

    private static final Pattern TRUSTED = Pattern.compile("10\\.0\\.0\\.\\d+");

    @Test
    void forwardedForIsBelievedOnlyFromATrustedProxy() {
        MockServerHttpRequest viaProxy = MockServerHttpRequest.get("/").remoteAddress(new InetSocketAddress("10.0.0.7", 443))
                .header("X-Forwarded-For", "203.0.113.9, 10.0.0.7").build();
        assertThat(RateLimitKeys.clientAddress(viaProxy, TRUSTED)).isEqualTo("203.0.113.9");

        MockServerHttpRequest spoofed = MockServerHttpRequest.get("/").remoteAddress(new InetSocketAddress("198.51.100.4", 443))
                .header("X-Forwarded-For", "1.2.3.4").build();
        assertThat(RateLimitKeys.clientAddress(spoofed, TRUSTED)).as("a client cannot pick its own bucket").isEqualTo("198.51.100.4");

        MockServerHttpRequest direct = MockServerHttpRequest.get("/").remoteAddress(new InetSocketAddress("198.51.100.4", 443)).build();
        assertThat(RateLimitKeys.clientAddress(direct, TRUSTED)).isEqualTo("198.51.100.4");
        assertThat(RateLimitKeys.clientAddress(viaProxy, null)).as("no trusted proxies configured").isEqualTo("10.0.0.7");
    }
}
