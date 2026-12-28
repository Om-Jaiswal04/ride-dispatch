package com.ridedispatch.common.test;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;

/**
 * Redis for integration tests; supplies {@code DataRedisConnectionDetails}. Boot recognizes the container as
 * Redis from its image name, so a plain {@link GenericContainer} is enough.
 */
@TestConfiguration(proxyBeanMethods = false)
public class RedisContainerConfig {

    static final int REDIS_PORT = 6379;

    @Bean
    @ServiceConnection
    GenericContainer<?> redisContainer() {
        return new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(REDIS_PORT);
    }
}
