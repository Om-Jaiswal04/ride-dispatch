plugins {
    id("rd.spring-boot-service")
}

description = "Driver WebSocket edge: authenticated connections, ping validation/throttling, publish to Kafka."

dependencies {
    implementation(project(":platform:common-observability"))
    implementation(project(":platform:common-events"))
    implementation(project(":platform:common-jwt"))

    implementation(libs.spring.boot.starter.webflux)
    implementation(libs.spring.boot.starter.security.oauth2.resource.server)
    implementation(libs.spring.boot.starter.kafka)
    implementation(libs.spring.boot.starter.actuator)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-domain"))
    testImplementation(project(":platform:common-test"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.awaitility)
    testImplementation(libs.spring.boot.starter.kafka.test)
}
