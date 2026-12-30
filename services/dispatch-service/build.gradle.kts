plugins {
    id("rd.spring-boot-service")
}

description = "Matching: dispatch sessions, driver reservation, offers, timeouts, assignment via trip-service."

dependencies {
    implementation(project(":platform:common-domain"))
    implementation(project(":platform:common-events"))
    implementation(project(":platform:common-web"))
    implementation(project(":platform:common-security"))
    implementation(project(":platform:driver-state"))
    implementation(project(":platform:common-observability"))
    implementation(libs.micrometer.java11)
    implementation(libs.resilience4j.circuitbreaker)

    implementation(libs.spring.boot.starter.data.redis)
    implementation(libs.spring.boot.starter.kafka)
    implementation(libs.spring.boot.starter.actuator)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-test"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.spring.boot.starter.kafka.test)
    testImplementation(libs.awaitility)
    testImplementation(libs.jqwik)
}
