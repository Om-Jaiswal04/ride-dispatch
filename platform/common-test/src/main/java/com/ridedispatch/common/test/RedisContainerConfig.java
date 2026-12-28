package com.ridedispatch.common.test;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;

/**
 * Redis for integration tests; supplies {@code DataRedisConnectionDetails}.
 *
 * <p>Testcontainers has no dedicated Redis class, so this is a plain {@link GenericContainer}. For a container
 * declared as a {@code @Bean}, Boot cannot inspect the image name before the bean exists, so the connection type
 * must be named explicitly ({@code name = "redis"}).
 */
@TestConfiguration(proxyBeanMethods = false)
public class RedisContainerConfig {

    static final int REDIS_PORT = 6379;

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
        return new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(REDIS_PORT);
    }
}
