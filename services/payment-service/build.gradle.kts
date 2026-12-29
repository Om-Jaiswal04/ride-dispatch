plugins {
    id("rd.spring-boot-service")
}

description = "Payments saga: holds at request, capture or void at the end, against a provider (ADR-0020)."

dependencies {
    implementation(project(":platform:common-observability"))
    implementation(project(":platform:common-domain"))
    implementation(project(":platform:common-events"))
    implementation(project(":platform:common-web"))
    implementation(project(":platform:common-security"))
    implementation(project(":platform:outbox"))
    implementation(libs.micrometer.java11)

    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.kafka)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.flyway.database.postgresql)
    implementation(libs.postgresql)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-test"))
    testImplementation(project(":services:mock-psp"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.jqwik)
    testImplementation(libs.awaitility)
    testImplementation(libs.spring.boot.starter.kafka.test)
}
