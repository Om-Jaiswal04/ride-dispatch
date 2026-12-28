package com.ridedispatch.common.security;

import java.util.Map;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(SecurityTestApplication.ProbeController.class)
class SecurityTestApplication {

    @RestController
    static class ProbeController {

        @GetMapping("/probe/me")
        Map<String, Object> me(AuthenticatedUser user) {
            return Map.of("id", user.id().toString(), "roles", user.roles(),
                    "vehicleType", user.vehicleType() == null ? "none" : user.vehicleType().name());
        }

        @PostMapping("/probe/rides")
        @PreAuthorize("hasRole('RIDER')")
        String riderOnly() {
            return "created";
        }

        @GetMapping("/public/ping")
        String ping() {
            return "pong";
        }
    }
}
