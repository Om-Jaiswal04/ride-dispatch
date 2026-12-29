plugins {
    id("rd.spring-boot-service")
}

description = "Live driver state: availability, location ingest from Kafka into Redis GEO, stale sweeping, nearby search."

dependencies {
    implementation(project(":platform:common-observability"))
    implementation(project(":platform:common-domain"))
    implementation(project(":platform:common-events"))
    implementation(project(":platform:common-web"))
    implementation(project(":platform:common-security"))
    implementation(project(":platform:driver-state"))

    implementation(libs.spring.boot.starter.data.redis)
    implementation(libs.spring.boot.starter.kafka)
    implementation(libs.spring.boot.starter.actuator)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-test"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.spring.boot.starter.kafka.test)
    testImplementation(libs.awaitility)
}
