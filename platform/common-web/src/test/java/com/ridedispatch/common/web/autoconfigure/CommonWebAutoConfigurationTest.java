package com.ridedispatch.common.web.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.web.error.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

class CommonWebAutoConfigurationTest {

    private final WebApplicationContextRunner web = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CommonWebAutoConfiguration.class, WebMvcAutoConfiguration.class));

    @Test
    void registersGlobalExceptionHandlerInServletApps() {
        web.run(ctx -> assertThat(ctx).hasSingleBean(GlobalExceptionHandler.class));
    }

    @Test
    void bootProblemDetailsHandlerBacksOff() {
        web.withPropertyValues("spring.mvc.problemdetails.enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(ResponseEntityExceptionHandler.class)
                        .hasSingleBean(GlobalExceptionHandler.class));
    }

    @Test
    void backsOffWhenTheServiceDefinesItsOwnHandler() {
        web.withUserConfiguration(CustomHandlerConfig.class)
                .run(ctx -> assertThat(ctx).hasSingleBean(ResponseEntityExceptionHandler.class)
                        .doesNotHaveBean(GlobalExceptionHandler.class));
    }

    @Test
    void doesNothingOutsideServletApps() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CommonWebAutoConfiguration.class))
                .run(ctx -> assertThat(ctx).doesNotHaveBean(GlobalExceptionHandler.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomHandlerConfig {

        @Bean
        ResponseEntityExceptionHandler customHandler() {
            return new ResponseEntityExceptionHandler() { };
        }
    }
}
