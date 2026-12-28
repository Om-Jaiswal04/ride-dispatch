package com.ridedispatch.common.test;

import org.testcontainers.utility.DockerImageName;

/**
 * Docker images used by integration tests. Pinned to exactly the tags in {@code infra/docker-compose.yml} so
 * tests run against the same versions as local dev — {@code ContainerImagesDriftTest} fails the build if they
 * diverge.
 */
public final class ContainerImages {

    public static final DockerImageName POSTGRES = DockerImageName.parse("postgres:17.12-alpine");
    public static final DockerImageName REDIS = DockerImageName.parse("redis:8.4.10-alpine");
    public static final DockerImageName KAFKA = DockerImageName.parse("apache/kafka:4.4.0");

    private ContainerImages() {
    }
}
