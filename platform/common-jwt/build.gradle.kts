plugins {
    id("rd.java-library")
    `java-test-fixtures`
}

description = "JWT claim names and validation rules, independent of the web stack (servlet or reactive)."

dependencies {
    api(libs.spring.security.oauth2.jose)

    // Test fixtures for every service's tests: mint RS256 tokens, serve a JWKS over HTTP.
    testFixturesImplementation(platform(libs.spring.boot.bom))
    testFixturesApi(libs.spring.security.oauth2.jose)
    testFixturesCompileOnly(libs.jspecify)

    testImplementation(libs.spring.boot.starter.test)
}
