package com.ridedispatch.common.web.autoconfigure;

import com.ridedispatch.common.web.shedding.LoadSheddingFilter;
import com.ridedispatch.common.web.shedding.LoadSheddingProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/** Registers {@link LoadSheddingFilter} first in the servlet filter chain (before Spring Security). */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnBooleanProperty(name = "rd.web.load-shedding.enabled", matchIfMissing = true)
@EnableConfigurationProperties(LoadSheddingProperties.class)
public class LoadSheddingAutoConfiguration {

    @Bean
    FilterRegistrationBean<LoadSheddingFilter> loadSheddingFilter(
            LoadSheddingProperties properties, ObjectProvider<MeterRegistry> meters) {
        FilterRegistrationBean<LoadSheddingFilter> registration = new FilterRegistrationBean<>(
                new LoadSheddingFilter(properties, meters.getIfAvailable(SimpleMeterRegistry::new)));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }
}
