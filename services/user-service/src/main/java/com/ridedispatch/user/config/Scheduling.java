package com.ridedispatch.user.config;

import com.ridedispatch.user.application.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Periodic housekeeping. Safe on every instance at once: the purge is an idempotent DELETE. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "rd.auth.purge.enabled", havingValue = "true", matchIfMissing = true)
class Scheduling {

    private static final Logger log = LoggerFactory.getLogger(Scheduling.class);

    private final AuthService auth;

    Scheduling(AuthService auth) {
        this.auth = auth;
    }

    @Scheduled(fixedDelayString = "${rd.auth.purge.interval:PT1H}", initialDelayString = "PT1M")
    void purgeExpiredSessions() {
        int deleted = auth.purgeExpiredSessions();
        if (deleted > 0) {
            log.info("Purged {} refresh tokens of expired sessions", deleted);
        }
    }
}
