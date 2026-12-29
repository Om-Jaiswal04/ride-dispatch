plugins {
    id("rd.spring-boot-service")
}

description = "Fare quotes (signed, ADR-0012) and surge pricing per H3 cell (Kafka Streams)."

dependencies {
    implementation(project(":platform:common-observability"))
    implementation(project(":platform:common-domain"))
    implementation(project(":platform:common-events"))
    implementation(project(":platform:common-web"))
    implementation(project(":platform:common-security"))
    implementation(project(":platform:driver-state"))
    implementation(project(":platform:quote"))

    implementation(libs.spring.boot.starter.data.redis)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.kafka)
    implementation(libs.kafka.streams)
    implementation(libs.h3)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-test"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.kafka.streams.test.utils)
    testImplementation(libs.spring.boot.starter.kafka.test)
    testImplementation(libs.awaitility)
}
