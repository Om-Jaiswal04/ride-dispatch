plugins {
    id("rd.spring-boot-service")
}

description = "Identity: rider/driver accounts, login, RS256 access tokens, rotating refresh tokens, JWKS."

dependencies {
    implementation(project(":platform:common-observability"))
    implementation(project(":platform:common-domain"))
    implementation(project(":platform:common-web"))
    implementation(project(":platform:common-security"))

    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.security.oauth2.jose)
    implementation(libs.flyway.database.postgresql)
    // Compile scope (not runtime-only): constraint names are read from PSQLException to map unique violations.
    implementation(libs.postgresql)
    runtimeOnly(libs.micrometer.registry.prometheus)

    testImplementation(project(":platform:common-test"))
    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.archunit.junit5)
}
