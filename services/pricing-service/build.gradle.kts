plugins {
    id("rd.spring-boot-service")
}

description = "Fare quotes (signed, ADR-0012) and surge pricing per H3 cell (Kafka Streams)."

dependencies {
    implementation(project(":platform:common-domain"))
    implementation(project(":platform:common-events"))
    implementation(project(":platform:common-web"))
    implementation(project(":platform:common-security"))
    implementation(project(":platform:driver-state"))
    implementation(project(":platform:quote"))

    implementation(libs.spring.boot.starter.data.redis)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.h3)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-test"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.archunit.junit5)
}
