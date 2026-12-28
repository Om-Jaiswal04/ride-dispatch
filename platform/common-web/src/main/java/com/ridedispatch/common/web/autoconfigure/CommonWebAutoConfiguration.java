package com.ridedispatch.common.web.autoconfigure;

import com.ridedispatch.common.web.error.GlobalExceptionHandler;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Registers {@link GlobalExceptionHandler} in every servlet service that depends on {@code common-web}.
 *
 * <p>Runs before {@link WebMvcAutoConfiguration} so that Boot's own {@code ProblemDetailsExceptionHandler}
 * (conditional on a missing {@link ResponseEntityExceptionHandler}) backs off. A service that defines its own
 * {@link ResponseEntityExceptionHandler} bean replaces ours.
 */
@AutoConfiguration(before = WebMvcAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommonWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(ResponseEntityExceptionHandler.class)
    GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }
}
