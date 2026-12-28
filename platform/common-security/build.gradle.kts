plugins {
    id("rd.java-library")
}

description = "Servlet JWT resource-server conventions: token validation, role mapping, 401/403 as Problem Details."

dependencies {
    api(project(":platform:common-web"))
    api(project(":platform:common-domain"))
    api(project(":platform:common-jwt"))
    api(libs.spring.boot.starter.security.oauth2.resource.server)

    testImplementation(testFixtures(project(":platform:common-jwt")))
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.actuator)
}
