pluginManagement {
    includeBuild("build-logic")
}

plugins {
    // Lets Gradle download a matching JDK toolchain on machines that don't have Java 25 installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "ride-dispatch"

include(
    "platform:common-domain",
    "platform:common-events",
    "platform:common-web",
    "platform:common-jwt",
    "platform:common-security",
    "platform:common-test",
    "platform:common-observability",
    "platform:driver-state",
    "platform:outbox",
    "platform:quote",
    "services:api-gateway",
    "services:dispatch-service",
    "services:location-service",
    "services:mock-psp",
    "services:payment-service",
    "services:pricing-service",
    "services:realtime-gateway",
    "services:user-service",
    "services:trip-service",
    "simulator",
    "load-tests",
)
