package com.ridedispatch.payment.application;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code rd.payments.*}.
 *
 * @param psp    the provider: base URL, API key (required, no default), connect and request timeouts
 * @param worker claims due payments every {@code interval}; a lease outlasts any provider call so a live worker is never
 *               overtaken
 */
@ConfigurationProperties("rd.payments")
public record PaymentSettings(Psp psp, @DefaultValue Worker worker) {

    public record Psp(URI baseUrl, String apiKey, @DefaultValue("1s") Duration connectTimeout, @DefaultValue("3s") Duration timeout) {

        @Override
        public String toString() {
            return "Psp[baseUrl=" + baseUrl + "]";
        }
    }

    public record Worker(@DefaultValue("true") boolean enabled, @DefaultValue("200ms") Duration interval,
            @DefaultValue("30s") Duration lease, @DefaultValue("50") int batch, @DefaultValue("32") int maxConcurrentCalls) {
    }

    public PaymentSettings {
        if (psp == null || psp.apiKey() == null || psp.apiKey().isBlank()) {
            throw new IllegalStateException("rd.payments.psp.base-url and rd.payments.psp.api-key must be configured");
        }
        if (worker.lease().compareTo(psp.timeout().plus(psp.connectTimeout()).multipliedBy(3)) < 0) {
            throw new IllegalStateException("rd.payments.worker.lease must be at least 3x the provider call time");
        }
    }
}
