package com.ridedispatch.user.config;

import com.ridedispatch.user.application.AuthProperties;
import com.ridedispatch.user.application.AuthService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Provisions {@code rd.auth.bootstrap-operator} at startup, if configured. Operators cannot sign up; in a real
 * deployment they would come from the company directory (SSO), which is out of scope here.
 */
@Component
class OperatorBootstrap implements ApplicationRunner {

    private final AuthProperties properties;
    private final AuthService auth;

    OperatorBootstrap(AuthProperties properties, AuthService auth) {
        this.properties = properties;
        this.auth = auth;
    }

    @Override
    public void run(ApplicationArguments args) {
        AuthProperties.BootstrapOperator operator = properties.bootstrapOperator();
        if (operator != null) {
            auth.ensureOperator(operator.name(), operator.email(), operator.phone(), operator.password());
        }
    }
}
