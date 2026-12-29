plugins {
    id("rd.spring-boot-service")
}

description = "Trip lifecycle: the trip state machine and source of truth for every ride."

dependencies {
    implementation(project(":platform:common-observability"))
    implementation(project(":platform:common-domain"))
    implementation(project(":platform:common-web"))
    implementation(project(":platform:common-security"))
    implementation(project(":platform:quote"))
    implementation(project(":platform:outbox"))

    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.kafka)
    implementation(project(":platform:common-events"))
    implementation(libs.flyway.database.postgresql)
    implementation(libs.postgresql)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-test"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.jqwik)
    testImplementation(libs.awaitility)
    testImplementation(libs.spring.boot.starter.kafka.test)
}
