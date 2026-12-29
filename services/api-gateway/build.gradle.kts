plugins {
    id("rd.spring-boot-service")
}

description = "Edge: routes /api/** to services, validates JWTs, maps edge failures to Problem Details."

dependencies {
    implementation(project(":platform:common-observability"))
    implementation(platform(libs.spring.cloud.bom))
    implementation(project(":platform:common-jwt"))

    implementation(libs.spring.cloud.starter.gateway.server.webflux)
    implementation(libs.spring.boot.starter.security.oauth2.resource.server)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.data.redis.reactive)   // rate limiting (token buckets in Redis)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(platform(libs.spring.cloud.bom))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(project(":platform:common-test"))
}
