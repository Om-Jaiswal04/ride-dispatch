plugins {
    id("rd.java-library")
    `java-test-fixtures`
}

description = "Servlet JWT resource-server conventions: token validation, role mapping, 401/403 as Problem Details."

dependencies {
    api(project(":platform:common-web"))
    api(project(":platform:common-domain"))
    api(libs.spring.boot.starter.security.oauth2.resource.server)

    // Test fixtures (used by services' tests): mint RS256 tokens and serve a JWKS over HTTP.
    testFixturesImplementation(platform(libs.spring.boot.bom))
    testFixturesApi(libs.spring.security.oauth2.jose)
    testFixturesCompileOnly(libs.jspecify)

    testImplementation(testFixtures(project(":platform:common-security")))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.actuator)
}
