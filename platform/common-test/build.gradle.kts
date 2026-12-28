plugins {
    id("rd.java-library")
}

description = "Shared test support: Testcontainers configurations with Spring Boot service connections."

dependencies {
    // Everything a service's tests need comes in through this one dependency.
    api(libs.spring.boot.starter.test)
    api(libs.spring.boot.testcontainers)
    api(libs.testcontainers.junit.jupiter)
    api(libs.testcontainers.postgresql)
    api(libs.testcontainers.kafka)
    api(libs.jackson.databind)

    testImplementation(project(":platform:common-events"))
    // Real clients for the container smoke test (runs only where Docker is available).
    testImplementation(libs.spring.boot.starter.jdbc)
    testImplementation(libs.spring.boot.starter.data.redis)
    testImplementation(libs.spring.boot.starter.kafka)
    testRuntimeOnly(libs.postgresql)
}

tasks.test {
    // The drift test reads these files; declaring them as inputs makes Gradle re-run it (instead of
    // reusing a cached result) whenever either file changes.
    inputs.file(rootProject.file("infra/docker-compose.yml")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(rootProject.file("infra/kafka/create-topics.sh")).withPathSensitivity(PathSensitivity.RELATIVE)
}
