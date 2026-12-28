package com.ridedispatch.common.web.error;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;

/** Minimal Boot app for exercising the auto-configured error handling end to end. */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import(ErrorScenariosController.class)
class TestApplication {
}
