package com.ridedispatch.common.web.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;

class LoadSheddingAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(LoadSheddingAutoConfiguration.class));

    @Test
    void registersTheFilterFirstInTheChain() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(FilterRegistrationBean.class);
            assertThat(ctx.getBean(FilterRegistrationBean.class).getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
        });
    }

    @Test
    void canBeDisabled() {
        runner.withPropertyValues("rd.web.load-shedding.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(FilterRegistrationBean.class));
    }
}
